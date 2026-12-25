package com.termoak.app.term

import com.termoak.app.EngineObjects
import com.termoak.app.R
import com.termoak.app.UiText
import com.termoak.app.uiText
import com.termoak.ffi.CommandEnded
import com.termoak.ffi.CommandSuggestion
import com.termoak.ffi.CommandWatcher
import com.termoak.ffi.LastCommandInfo
import com.termoak.ffi.HostKeyChange
import com.termoak.ffi.KeyModifiers
import com.termoak.ffi.LineTracker
import com.termoak.ffi.PromptField
import com.termoak.ffi.ScreenEvent
import com.termoak.ffi.TerminalKey
import com.termoak.ffi.TerminalScreen
import com.termoak.ffi.commandEchoed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** What the terminal needs to ask the user. */
sealed class Pending {
    /** First connection to a host: trust its key? */
    class HostKey(
        val host: String,
        val keyType: String,
        val fingerprint: String,
        val answer: (Boolean) -> Unit,
    ) : Pending()

    /**
     * The key of a known host is not the one saved (it may be someone
     * impersonating it): trust the new one (it replaces the old one) or not.
     */
    class HostKeyChanged(val change: HostKeyChange, val answer: (Boolean) -> Unit) : Pending()

    /** Password, passphrase or keyboard-interactive questions (`null`: cancel). */
    class Credentials(
        val title: UiText,
        val instructions: String,
        val fields: List<PromptField>,
        val answer: (List<String>?) -> Unit,
    ) : Pending()
}

sealed class TermState {
    /** Sleeping tab: a server session that hasn't been attached yet. */
    data object Asleep : TermState()
    data class Connecting(val message: UiText) : TermState()
    data object Running : TermState()
    data class Closed(val message: UiText) : TermState()
}

/** Something typed in a terminal, to repeat it in others (broadcast input). */
sealed class TermInput {
    data class Text(val text: String, val modifiers: KeyModifiers) : TermInput()
    data class Key(val key: TerminalKey, val modifiers: KeyModifiers) : TermInput()
    data class Paste(val text: String) : TermInput()
    /** A key of a hardware keyboard, already resolved (each terminal encodes it with its own modes). */
    data class Stroke(val stroke: KeyStroke) : TermInput()
}

/**
 * Asks about a changed host key through [pending] (the connection waits on
 * its own thread) and gives the answer; no answer in a minute is no.
 */
internal fun askChangedKey(pending: MutableStateFlow<Pending?>, change: HostKeyChange): Boolean {
    val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
    pending.value = Pending.HostKeyChanged(change) { answer.complete(it) }
    return kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(60_000) { answer.await() } ?: false }
        .also { pending.value = null }
}

/** The first, generic connecting step ("Connecting…"), before the real ones. */
val InitialConnecting = TermState.Connecting(uiText(R.string.term_connecting))

/**
 * A terminal open in the app: local (SSH from the phone) or a session that
 * lives on the server. It keeps the emulator ([TerminalScreen]) and what has
 * to be asked to the user. Callbacks arrive on background threads.
 */
abstract class TermSession(
    val label: String,
    val hostId: String?,
    /** Account of the host or the server session (`null`: This device, or the current account). */
    val accountId: String? = null,
) {
    val id: String = UUID.randomUUID().toString()
    /** When the tab was opened (for the Connections list). */
    val openedAt: Long = System.currentTimeMillis()
    val screen: TerminalScreen = EngineObjects.newScreen()

    /** The colour theme in use (an id of [TerminalThemes]; `null`: the emulator's default until one is set). */
    @Volatile var themeId: String? = null
        private set

    /** Uses the theme [id] (the host's, or the app's): only this terminal's colours change. */
    fun setTheme(id: String) {
        if (themeId == id) return
        themeId = id
        runCatching { screen.setTheme(id) }
        onScreenChanged()
    }

    // ----- Commands and the AI in the terminal (the desktop's, through the engine) -----

    /** Follows the commands (shell integration OSC 133/633, or the prompt coming back). */
    private val watcher: CommandWatcher = EngineObjects.newWatcher(screen)
    private val _lastCommand = MutableStateFlow<LastCommandInfo?>(null)
    /** The last command that ended here (the copilot's chip; not full-screen programs). */
    val lastCommand: StateFlow<LastCommandInfo?> = _lastCommand
    private val _failed = MutableStateFlow<LastCommandInfo?>(null)
    /** A command that failed: "Command failed · Explain · Fix" (`null`: no chip). */
    val failedCommand: StateFlow<LastCommandInfo?> = _failed
    /** The chip can show: the setting is on and there is an AI to ask (set by [Sessions]). */
    @Volatile var fixChipAllowed: () -> Boolean = { false }
    /** The key bar's AI key or Ctrl+Enter: a `# request` line becomes a command (set by the screen). */
    @Volatile var onAiRequest: () -> Unit = {}
    /** Enter at the shell's line (set by [Sessions]). */
    @Volatile var onEnter: () -> Unit = {}
    private var idleJob: kotlinx.coroutines.Job? = null
    private var chipJob: kotlinx.coroutines.Job? = null

    /** The chip's ×, or Explain / Fix taken. */
    fun dismissFailed() {
        _failed.value = null
    }

    private fun commandEnded(e: CommandEnded) {
        val last = e.last ?: return
        _lastCommand.value = last
        if (last.failure == null || !canType || !fixChipAllowed()) return
        _failed.value = last
        chipJob?.cancel()
        chipJob = scope.launch {
            kotlinx.coroutines.delay(FIX_CHIP_MS)
            if (_failed.value == last) _failed.value = null
        }
    }

    /** Enter at the shell's line: a command may start ([command]: the typed line if it's known). */
    private fun commandEntered(command: String?, prompt: String) {
        _failed.value = null
        onEnter()
        if (!watcher.enter(command, prompt)) return
        // Without shell integration it ends when the prompt is back and the output is quiet.
        idleJob?.cancel()
        idleJob = scope.launch {
            while (watcher.waitingForPrompt()) {
                kotlinx.coroutines.delay(500)
                val (before, afterBlank) = cursorProbe()
                watcher.idle(screen.alternateScreen(), before, afterBlank)?.let {
                    commandEnded(it)
                    return@launch
                }
            }
        }
    }

    /** The text before the cursor on its row, and whether the rest of the row is blank. */
    private fun cursorProbe(): Pair<String, Boolean> {
        val snap = screen.snapshot()
        val c = snap.cursor ?: return "" to true
        val cells = Suggestions.cells(snap.lines.getOrNull(c.row.toInt()), snap.cols.toInt())
        val col = c.col.toInt().coerceIn(0, cells.size)
        return cells.copyOfRange(0, col).joinToString("") to cells.copyOfRange(col, cells.size).all { it.isBlank() }
    }

    /**
     * The line being typed, as the screen shows it with the cursor at its
     * end (`null` in full-screen programs or when it isn't known): for a
     * `# request`.
     */
    fun typedLine(): String? {
        if (screen.alternateScreen() || !line.atEnd()) return null
        val current = line.current()?.takeIf { it.isNotEmpty() } ?: return null
        return current.takeIf { commandEchoed(it, cursorLine(), true) }
    }

    /**
     * Types a command the AI proposed, never with Enter: in place of its
     * `# request` line ([replacing]) if that is still the line being typed.
     * Only here (not broadcast to other panes).
     */
    fun typeAiCommand(command: String, replacing: String?) {
        val text = runCatching { com.termoak.ffi.typeableCommand(command) }.getOrDefault(command.trim())
        if (text.isEmpty()) return
        val erase = if (replacing != null && typedLine() == replacing) TerminalAiRules.eraseBytes(replacing) else ByteArray(0)
        write(erase + text.toByteArray())
    }

    /** What the AI gets about the screen: its end (the engine hides secrets before sending it). */
    fun screenTail(): String = runCatching {
        com.termoak.ffi.textTail(screen.screenText(), 60u, 4000u)
    }.getOrDefault("")

    /** Grows with every piece of output (find refreshes its count when it changed). */
    @Volatile var outputSerial = 0L
        private set
    /**
     * Lines that went into the scrollback since the terminal opened, so a
     * selection follows its text as new output pushes it up; `-1` once the
     * scrollback is full (lines then leave it at the top: it can't be told).
     */
    @Volatile var historyShift = 0L
        private set
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    protected val _state = MutableStateFlow<TermState>(InitialConnecting)
    val state: StateFlow<TermState> = _state

    protected val _accessNeed = MutableStateFlow<com.termoak.app.data.AccessRules.AccessNeed?>(null)
    /**
     * Connecting needs an approved access window (teams security, 0.7 phase
     * 4d): the terminal shows "Approval needed" with Request access, then
     * "Waiting for approval", and connects by itself when the window opens.
     */
    val accessNeed: StateFlow<com.termoak.app.data.AccessRules.AccessNeed?> = _accessNeed

    /** A connection error: remembers the need for an approval it says (or forgets it). */
    protected fun noteAccessError(e: Throwable) {
        _accessNeed.value = com.termoak.app.data.AccessTexts.needOf(e, hostId)
    }

    /** What an end-to-end encrypted host needs before it connects (0.7 phase 5c). */
    enum class E2eeNeed {
        /** This device can't open the host's credentials yet: unlock E2EE here. */
        UNLOCK,
        /** A server session: the server can only use the credentials this device sends for it (ask first). */
        SEND,
    }

    protected val _e2eeNeed = MutableStateFlow<E2eeNeed?>(null)
    /** The terminal shows a card with Unlock, or "Send this host's credentials for this session?". */
    val e2eeNeed: StateFlow<E2eeNeed?> = _e2eeNeed

    /** A connection error: remembers what an E2EE host needs (or forgets it). */
    protected fun noteE2eeError(e: Throwable) {
        _e2eeNeed.value = when {
            com.termoak.app.data.E2eeTexts.needsUnlock(e) -> E2eeNeed.SEND
            com.termoak.app.data.E2eeTexts.isLocked(e) -> E2eeNeed.UNLOCK
            else -> null
        }
    }

    /** This device was unlocked: connect again. */
    fun e2eeUnlocked() {
        if (_e2eeNeed.value == null) return
        _e2eeNeed.value = null
        reconnect()
    }

    /** The window opened (or the host no longer needs one): connect again. */
    fun accessGranted() {
        if (_accessNeed.value == null) return
        _accessNeed.value = null
        reconnect()
    }
    /** Since when it is connected (ms), `null` while not (the Connections list's timer, as on iOS). */
    @Volatile var connectedAt: Long? = null
        private set

    init {
        scope.launch {
            state.collect { st ->
                when (st) {
                    TermState.Running -> if (connectedAt == null) connectedAt = System.currentTimeMillis()
                    else -> connectedAt = null
                }
            }
        }
    }
    protected val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending
    protected val _title = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = _title
    protected val _live = MutableStateFlow(LiveShare())
    /** Who else is in it and who has the keyboard (shared terminals). */
    val live: StateFlow<LiveShare> = _live
    private val _toasts = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    /** Short notices for whoever looks at this terminal ("You have the keyboard"...). */
    val toasts: SharedFlow<UiText> = _toasts
    /** Requests and notices for the whole app (set by [Sessions]). */
    @Volatile var onShareNotice: (ShareNotice) -> Unit = {}

    protected fun toast(text: UiText) {
        _toasts.tryEmit(text)
    }

    /** Ctrl and Alt from the key bar: they apply to the next key press. */
    val ctrl = MutableStateFlow(false)
    val alt = MutableStateFlow(false)
    /** Cursor gestures "With a button": one finger moves the cursor (instead of scrolling). */
    val cursorByButton = MutableStateFlow(false)

    // ----- Command suggestions and history (the iOS app's) -----

    /** Autocompletion and history (set by [Sessions]; `null`: none). */
    @Volatile var assist: CommandAssist? = null
    /** The host's system (`SshHost.os`), to suggest the right package manager. */
    @Volatile var hostOs: String? = null
    /** What is typed, to know the command sent with Enter and to complete it. */
    private val line: LineTracker = EngineObjects.newLineTracker()
    private val _suggestions = MutableStateFlow<List<CommandSuggestion>>(emptyList())
    /** How to continue the line being typed (history, snippets, commands). */
    val suggestions: StateFlow<List<CommandSuggestion>> = _suggestions
    private val _awaitingEcho = MutableStateFlow(false)
    /** Something was typed and the shell hasn't shown it yet: the dimmed rest hides so it doesn't jump. */
    val awaitingEcho: StateFlow<Boolean> = _awaitingEcho
    /** Look for suggestions as soon as the echo of what was typed arrives. */
    @Volatile private var suggestAfterEcho = false
    private val query = AtomicInteger()

    /** Needs a redraw (from any thread). */
    @Volatile var onScreenChanged: () -> Unit = {}
    /** The remote program wants to copy text (OSC 52). */
    @Volatile var onCopy: (String) -> Unit = {}
    @Volatile var onBell: () -> Unit = {}

    /** Sleeping: it attaches when first opened ([Sessions.wake]). */
    val asleep: Boolean get() = _state.value == TermState.Asleep

    /** Leaves the tab sleeping, without connecting (before [start]). */
    fun sleep() {
        _state.value = TermState.Asleep
    }

    /** Lives on the server: closing the tab only detaches. */
    abstract val persistent: Boolean

    /**
     * Round trip in milliseconds for the latency badge, or `null` when
     * unknown (not connected, no answer in time): to the host from the
     * phone, or to the Termoak server for a server session.
     */
    open suspend fun latencyMs(): Double? = null

    /** Seconds without an answer while the terminal waits for the network (Mosh), or `null`. */
    open fun silentSecs(): Int? = null

    abstract fun start()
    protected abstract fun send(bytes: ByteArray)
    protected abstract fun resizeRemote(cols: UInt, rows: UInt)
    /** Drops the connection (a server session stays alive). */
    protected abstract fun release()

    /** Connects again after closing. */
    open fun reconnect() {
        _accessNeed.value = null
        _e2eeNeed.value = null
        release()
        screen.reset()
        forgetLine()
        _state.value = TermState.Connecting(uiText(R.string.term_reconnecting))
        start()
    }

    /** Processes terminal output (terminal thread). */
    protected fun output(data: ByteArray) {
        val before = screen.historySize()
        for (event in screen.feed(data)) {
            when (event) {
                is ScreenEvent.Write -> send(event.data)
                is ScreenEvent.Title -> _title.value = event.title.ifBlank { null }
                is ScreenEvent.ResetTitle -> _title.value = null
                is ScreenEvent.Copy -> onCopy(event.text)
                is ScreenEvent.Bell -> onBell()
            }
        }
        // Commands start and end (the Explain/Fix chip, the copilot's context).
        val ev = runCatching { watcher.output(data, screen.alternateScreen()) }.getOrNull()
        if (ev?.started == true) _failed.value = null
        ev?.ended?.let { e -> scope.launch { commandEnded(e) } }
        val after = screen.historySize()
        if (historyShift >= 0) historyShift = if (after > before || after < SCROLLBACK) historyShift + (after.toLong() - before.toLong()).coerceAtLeast(0) else -1
        outputSerial++
        if (_awaitingEcho.value) _awaitingEcho.value = false
        if (suggestAfterEcho) {
            suggestAfterEcho = false
            requestSuggestions()
        }
        onScreenChanged()
    }

    private fun modifiers(): KeyModifiers {
        val m = KeyModifiers(shift = false, alt = alt.value, ctrl = ctrl.value)
        ctrl.value = false
        alt.value = false
        return m
    }

    /** Typing reaches the terminal (not while someone else has the keyboard). */
    val canType: Boolean get() = _live.value.canWrite

    fun write(bytes: ByteArray) {
        if (bytes.isEmpty() || _state.value != TermState.Running || !canType) return
        screen.scrollToBottom()
        trackLine(bytes)
        send(bytes)
        typed()
    }

    /**
     * Saves in the history the line sent with Enter, only if the screen
     * showed it as it is (so passwords and lines the shell changed on its
     * own are not saved).
     */
    private fun trackLine(bytes: ByteArray) {
        if (screen.alternateScreen()) {
            // vim, less, htop...: there is no shell line.
            line.forget()
            return
        }
        val a = assist
        val pending = line.current()
        // Enter at the shell's line (not a bracketed paste, which the shell doesn't run): a command may start.
        val enter = bytes.contains(0x0d) && !TerminalAiRules.isBracketedPaste(bytes)
        // The screen's line only when it's needed (it reads the whole screen).
        val screenLine = if (enter || !pending.isNullOrEmpty()) cursorLine() else ""
        val known = !pending.isNullOrEmpty() && commandEchoed(pending, screenLine, true)
        val echoed = a != null && known
        if (enter) {
            val typed = if (known) pending else null
            commandEntered(typed, TerminalAiRules.prompt(screenLine, typed))
        }
        val sent = line.feed(bytes)
        val host = hostId
        if (a != null && echoed && sent != null && sent == pending && host != null) {
            scope.launch(Dispatchers.IO) { a.record(host, sent) }
        }
    }

    /** After typing: suggestions come with the echo; meanwhile the ones that still fit stay. */
    private fun typed() {
        if ((assist?.mode ?: SuggestionMode.OFF) == SuggestionMode.OFF) {
            if (_suggestions.value.isNotEmpty()) _suggestions.value = emptyList()
            return
        }
        suggestAfterEcho = true
        _awaitingEcho.value = true
        val l = line.current()
        _suggestions.value = if (l != null && line.atEnd() && l.isNotBlank()) Suggestions.narrow(_suggestions.value, l) else emptyList()
    }

    /** Text of the cursor's line on screen (wrapped rows joined). */
    private fun cursorLine(): String {
        val snap = screen.snapshot()
        val cursor = snap.cursor ?: return ""
        return Suggestions.cursorLine(snap.lines, cursor.row.toInt(), snap.cols.toInt())
    }

    /**
     * Suggestions for the typed line: only if it is known, the cursor is at
     * its end and the screen shows it. Computed off the terminal's thread;
     * discarded if more was typed meanwhile.
     */
    private fun requestSuggestions() {
        val a = assist
        val current = line.current()
        if (a == null || a.mode == SuggestionMode.OFF || _state.value != TermState.Running || screen.alternateScreen() ||
            !line.atEnd() || current.isNullOrBlank() || !commandEchoed(current, cursorLine(), true)
        ) {
            if (_suggestions.value.isNotEmpty()) _suggestions.value = emptyList()
            return
        }
        val n = query.incrementAndGet()
        val host = hostId
        val os = hostOs
        scope.launch(Dispatchers.Default) {
            val r = a.complete(host, os, current)
            if (n == query.get() && line.current() != null) _suggestions.value = r
        }
    }

    /** New, unknown line (after reconnecting). */
    private fun forgetLine() {
        watcher.reset()
        idleJob?.cancel()
        _failed.value = null
        _lastCommand.value = null
        line.reset()
        query.incrementAndGet()
        _suggestions.value = emptyList()
    }

    /**
     * "Clear": the scrollback goes and, outside full-screen programs, the
     * screen too, with Ctrl+L to the shell so it draws its prompt again at
     * the top (the desktop's Clear). Nothing is typed in a read-only terminal.
     */
    fun clear() {
        val full = screen.alternateScreen()
        // ED 3 (the scrollback) and, at the shell, home and ED 2: only this screen, not sent anywhere.
        runCatching { screen.feed((if (full) "\u001b[3J" else "\u001b[H\u001b[2J\u001b[3J").toByteArray()) }
        line.reset()
        _suggestions.value = emptyList()
        if (!full) write(byteArrayOf(0x0c))
        onScreenChanged()
    }

    /** Types the rest of a suggestion (without Enter). */
    fun accept(s: CommandSuggestion) = input(TermInput.Text(s.insert, KeyModifiers(shift = false, alt = false, ctrl = false)))

    /**
     * → with suggestions next to the cursor accepts the first one, like on
     * the desktop. Whether it did.
     */
    fun acceptFirstSuggestion(): Boolean {
        if (assist?.mode != SuggestionMode.CURSOR || ctrl.value || alt.value) return false
        val first = _suggestions.value.firstOrNull() ?: return false
        accept(first)
        return true
    }

    /**
     * Runs a command (history, snippet): types it and presses Enter. It is
     * saved in the history directly (we know what it is) and the line starts over.
     */
    fun run(command: String) {
        paste(command)
        key(TerminalKey.Enter)
        line.reset()
        query.incrementAndGet()
        _suggestions.value = emptyList()
        val a = assist
        val host = hostId
        if (a != null && host != null && !command.contains('\n')) scope.launch(Dispatchers.IO) { a.record(host, command.trim()) }
    }

    /**
     * A key of the key bar or the quick panel. Ctrl and Alt stay pressed
     * until the next key, which they apply to (its first step). Paste is
     * the screen's ([onPaste]), which asks first for several lines.
     */
    fun press(key: BarKey, onPaste: () -> Unit) {
        when (val a = key.action) {
            is BarAction.Modifier -> if (a.ctrl) ctrl.value = !ctrl.value else alt.value = !alt.value
            BarAction.Paste -> {
                takeStickyModifiers()
                onPaste()
            }
            BarAction.Ai -> {
                takeStickyModifiers()
                onAiRequest()
            }
            is BarAction.Steps -> {
                if (a.steps == listOf(BarStep.Special(BarSpecial.RIGHT)) && acceptFirstSuggestion()) return
                val (c, al) = takeStickyModifiers()
                keyInputs(a.steps, c, al).forEach { input(it) }
            }
        }
    }

    /**
     * Mirror of what is typed here (keys, text and pastes), for broadcast
     * input in the split view: the other panes apply it with [apply].
     */
    @Volatile var onInput: ((TermInput) -> Unit)? = null

    fun text(text: String) = input(TermInput.Text(text, modifiers()))

    fun key(key: TerminalKey, shift: Boolean = false) = input(TermInput.Key(key, modifiers().copy(shift = shift)))

    fun paste(text: String) = input(TermInput.Paste(text))

    /**
     * An arrow from the cursor gestures: encoded like the key bar's (the
     * application cursor mode included), broadcast like typing, and without
     * taking the key bar's Ctrl and Alt.
     */
    fun arrow(key: TerminalKey) = input(TermInput.Key(key, KeyModifiers(shift = false, alt = false, ctrl = false)))

    /** A key of a hardware keyboard (with the key bar's Ctrl and Alt already applied). */
    fun stroke(stroke: KeyStroke) = input(TermInput.Stroke(stroke))

    /** Takes the key bar's Ctrl and Alt for a key of a hardware keyboard. */
    fun takeStickyModifiers(): Pair<Boolean, Boolean> {
        val m = ctrl.value to alt.value
        ctrl.value = false
        alt.value = false
        return m
    }

    /** The modes that change what keys send, now (the emulator's). */
    fun keyModes(): KeyModes {
        val m = screen.modes()
        return KeyModes(appCursor = m.appCursor, appKeypad = m.appKeypad)
    }

    private fun input(input: TermInput) {
        apply(input)
        onInput?.invoke(input)
    }

    /**
     * Types [input] here, encoded for this terminal's own modes (cursor
     * keys, bracketed paste...): what another pane broadcasts.
     */
    fun apply(input: TermInput) {
        when (input) {
            is TermInput.Text -> if (input.modifiers.ctrl || input.modifiers.alt) {
                input.text.codePoints().forEach { cp -> write(screen.character(String(Character.toChars(cp)), input.modifiers)) }
            } else {
                write(input.text.toByteArray())
            }
            is TermInput.Key -> write(screen.key(input.key, input.modifiers))
            is TermInput.Paste -> write(screen.paste(input.text))
            is TermInput.Stroke -> write(KeyEncoder.encode(input.stroke, keyModes()))
        }
    }

    /**
     * The program asked for bracketed paste (modern shells, vim...): a paste
     * is not run line by line until Enter is pressed.
     */
    val bracketedPaste: Boolean
        get() = runCatching { screen.modes().bracketedPaste }.getOrDefault(false)

    open fun resize(cols: Int, rows: Int) {
        if (cols.toUInt() == screen.cols() && rows.toUInt() == screen.rows()) return
        screen.resize(cols.toUInt(), rows.toUInt())
        resizeRemote(cols.toUInt(), rows.toUInt())
        onScreenChanged()
    }

    // ----- Owner actions on a shared terminal (no-ops if it isn't shared) -----

    open fun allowJoin(participantId: String) {}
    open fun denyJoin(participantId: String) {}
    /** Hands the keyboard over for [minutes] (1-240), or until it is given back or taken (`null`). */
    open fun grantControl(participantId: String, minutes: UInt? = null) {}
    open fun denyControl(participantId: String) {}
    open fun takeControl() {}
    /** Sends someone away; with [block], their invitation is revoked too. */
    open fun kick(participantId: String, block: Boolean) {}

    open fun close() {
        release()
        scope.cancel()
        watcher.close()
        screen.close()
        line.close()
    }

    private companion object {
        /** The emulator's scrollback (TerminalScreen with 0: 10,000 lines). */
        const val SCROLLBACK = 10_000u
        /** How long the "Command failed" chip stays if nothing else happens (the desktop's). */
        const val FIX_CHIP_MS = 60_000L
    }
}
