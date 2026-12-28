package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import io.github.clementpoiret.ltandroid.policy.GateVerdict
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.policy.InputPolicyEngine
import io.github.clementpoiret.ltandroid.policy.PolicyConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.UUID

/** Metadata only. [activePackage] is null unless the user allowed the app and its field is being checked. */
data class SessionDiagnostics(
    val sessionId: String?,
    val fsmState: FsmState,
    val lastGateVerdict: GateVerdict?,
    val lastEditOutcome: EditOutcome?,
    val activePackage: String?,
)

/**
 * Checks the one field that has input focus.
 *
 * The public commands may be called from any thread and only enqueue: a single coroutine owns all mutable state. Reads,
 * checks and edits run beside it and enqueue their results, which are dropped once they no longer fit that state.
 */
class SessionController(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val policyEngine: InputPolicyEngine,
    private val policyConfig: () -> PolicyConfig,
    private val checkPipeline: CheckPipeline,
    private val backendConfig: BackendConfigPort,
    private val editorBridge: EditorBridgePort,
    private val dictionaryRules: DictionaryRulePort,
    private val appPolicies: AppPolicyPort,
    private val settings: SettingsPort,
    private val traces: VolatileTraceRingBuffer,
    private val onManualRetry: () -> Unit,
    private val onSaveFailed: () -> Unit,
) {
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)

    /** Holds every reference to the user's text, so dropping it releases all of them at once. */
    @Volatile
    private var session: Session? = null
    private var state = FsmState.IDLE
    private var attachedField: AttachedField? = null
    private var lastGateVerdict: GateVerdict? = null
    private var lastEditOutcome: EditOutcome? = null
    private var packageLabel = ""

    /** The debounce, the cooldown or the all-clear badge: each belongs to a different state, so one timer is enough. */
    private val stateTimer = Timer()
    private val idleTimer = Timer()

    private val mutableUiState = MutableStateFlow<SessionUiState>(SessionUiState.Hidden)
    private val mutableDiagnostics = MutableStateFlow(SessionDiagnostics(null, state, null, null, null))

    val uiState: StateFlow<SessionUiState> = mutableUiState.asStateFlow()
    val diagnostics: StateFlow<SessionDiagnostics> = mutableDiagnostics.asStateFlow()

    init {
        scope.launch(dispatcher) {
            for (command in commands) execute(command)
        }
        scope.launch(dispatcher) {
            merge(
                dictionaryRules.observeDictionary(),
                dictionaryRules.observeDisabledRules(),
                appPolicies.observePolicies(),
                settings.observeRuntimeSettings(),
                backendConfig.observeBackendReady(),
            ).collect { post(::onConfigurationChanged) }
        }
    }

    fun isVolatileMemoryEmpty(): Boolean = session == null && uiState.value == SessionUiState.Hidden

    /**
     * [isNodeSensitive] may block on the target app, so it never runs on the caller's thread. [allowReading] is called
     * once every rule has let the field pass.
     */
    fun onStartInput(
        context: InputContext,
        restarting: Boolean,
        allowReading: () -> Unit,
        isNodeSensitive: () -> Boolean,
    ) = post {
        val restarted = attachedField?.takeIf { restarting && it.context == context }
        if (restarted?.dismissed == true) return@post

        val field = AttachedField(context, allowReading, isNodeSensitive)
        attachedField = field
        val current = session
        if (restarted != null && current != null) {
            // Browsers restart the input after many edits, which must not cost the user the cards or the undo.
            val verdict = evaluateGate(context, isNodeSensitive)
            if (verdict == GateVerdict.ALLOWED) {
                moveTo(state, verdict.name)
                restartIdleTimer()
                allowReading()
                requestRead(current)
            } else {
                endSession(FsmState.EXCLUDED, verdict.name)
            }
        } else {
            if (state != FsmState.IDLE) endSession(FsmState.IDLE, "INPUT_SWITCHED")
            startSession(field)
        }
    }

    fun onSelectionUpdated() =
        post {
            val current = session
            val field = attachedField
            if (current != null) {
                restartIdleTimer()
                requestRead(current)
            } else if (state == FsmState.IDLE && field != null) {
                startSession(field)
            }
        }

    fun onFinishInput() = post { detach("FINISH_INPUT") }

    fun onScreenOff() = post { detach("SCREEN_OFF") }

    fun onServiceUnbound() = post { detach("SERVICE_UNBOUND") }

    /** The user reads or scrolls the suggestions, which nothing else would report before the idle limit. */
    fun onSuggestionsUsed() = postForSession { }

    fun onManualCheck() = postForSession { requestRead(it, CheckTrigger.MANUAL) }

    fun onApplyReplacement(
        matchId: String,
        replacement: String,
    ) = postForMatch(matchId) { s, match ->
        val snapshot = s.snapshot
        val absStart = match.absStart
        if (snapshot == null || absStart == null || !canEdit(s)) return@postForMatch

        val caret = snapshot.windowAbsoluteOffset + snapshot.selectionEnd
        runEdit(s, match, { editorBridge.applyReplacement(match, replacement, caret) }) {
            val text = snapshot.text.replaceRange(match.windowStart, match.windowEnd, replacement)
            // The text the next read should find, which tells the user's own edits apart from this one.
            s.snapshot = snapshot.copy(text = text)
            s.matches =
                MatchVerifier.shiftRemainingMatches(s.matches, match, replacement).map { it.withContextFrom(text) }
            s.undo = UndoSnapshot(absStart, match.originalText, replacement)
            s.unreadEdit = EditOutcome.APPLIED_VERIFIED
            requestRead(s)
        }
    }

    fun onUndo() =
        postForSession { s ->
            val undo = s.undo
            if (undo == null || !canEdit(s)) return@postForSession

            runEdit(s, match = null, { editorBridge.applyUndo(undo) }) {
                s.undo = null
                s.matches = emptyList()
                moveTo(FsmState.CHECKING, "UNDO_APPLIED")
                requestRead(s, CheckTrigger.MANUAL)
            }
        }

    fun onSelectLanguage(tag: String) =
        postForSession { s ->
            s.languageOverride = tag
            requestRead(s, CheckTrigger.MANUAL)
        }

    fun onIgnoreOnce(matchId: String) =
        postForMatch(matchId) { s, match -> s.ignoredKeys += IgnoredMatchKey(match.ruleId, match.originalText) }

    /** Names and jargon are what people add, so the word counts in every language and in any capitalisation. */
    fun onAddToDictionary(matchId: String) =
        postForMatch(matchId) { _, match ->
            persist { dictionaryRules.addWord(match.originalText, caseSensitive = false, languageTag = null) }
        }

    fun onDisableRule(
        matchId: String,
        onlyThisApp: Boolean,
    ) = postForMatch(matchId) { s, match ->
        persist { dictionaryRules.disableRule(match.ruleId, s.packageName.takeIf { onlyThisApp }) }
    }

    fun onSwipeDismiss() =
        postForSession {
            attachedField?.dismissed = true
            endSession(FsmState.EXCLUDED, "DISMISSED")
        }

    fun onRetry() =
        postForSession { s ->
            onManualRetry()
            requestRead(s, CheckTrigger.MANUAL)
        }

    fun onForceReadOnlyToggled(enabled: Boolean) =
        postForSession { s -> persist { appPolicies.setForceReadOnly(s.packageName, enabled) } }

    private fun post(command: () -> Unit) {
        commands.trySend(command)
    }

    /** For actions of the user, all of which restart the idle limit. They mean nothing once their session has ended. */
    private fun postForSession(command: (Session) -> Unit) =
        post {
            session?.let {
                restartIdleTimer()
                command(it)
            }
        }

    private fun postForMatch(
        matchId: String,
        command: (Session, MatchProposal) -> Unit,
    ) = postForSession { s -> visibleMatches(s).find { it.id == matchId }?.let { command(s, it) } }

    private fun execute(command: () -> Unit) {
        try {
            command()
            publish()
        } catch (e: Exception) {
            // Losing this coroutine would silently stop all checking until the process restarts. Only the kind of
            // failure is recorded, because the message of an exception may quote the user's text.
            fail("COMMAND_FAILED")
            publish()
        }
    }

    private fun publish() {
        val current = session
        mutableUiState.value = current?.let(::uiStateOf) ?: SessionUiState.Hidden
        mutableDiagnostics.value =
            SessionDiagnostics(current?.id, state, lastGateVerdict, lastEditOutcome, current?.packageName)
    }

    private fun moveTo(
        next: FsmState,
        reasonCode: String,
        httpStatus: Int? = null,
        editOutcome: EditOutcome? = null,
    ) {
        val current = session
        traces.record(
            TraceEvent(
                timestampMs = clock(),
                sessionId = current?.id.orEmpty(),
                checkId = current?.checkId ?: 0,
                documentRevision = current?.revision ?: 0,
                fromState = state,
                toState = next,
                reasonCode = reasonCode,
                packageOrSentinel = packageLabel,
                utf16Length = current?.snapshot?.text?.length ?: 0,
                httpStatus = httpStatus,
                editOutcome = editOutcome,
            ),
        )
        state = next
    }

    // Session lifecycle

    private fun evaluateGate(
        context: InputContext,
        isNodeSensitive: () -> Boolean,
    ): GateVerdict {
        val verdict =
            policyEngine.evaluate(context, policyConfig()) {
                try {
                    isNodeSensitive()
                } catch (e: Exception) {
                    // A field that cannot be inspected may be a password, so it is treated as one.
                    packageLabel = VolatileTraceRingBuffer.redactPackage(GateVerdict.DENIED_NODE_SENSITIVE, null)
                    moveTo(state, "NODE_CHECK_FAILED")
                    true
                }
            }
        lastGateVerdict = verdict
        packageLabel = VolatileTraceRingBuffer.redactPackage(verdict, context.packageName)
        return verdict
    }

    private fun startSession(field: AttachedField) {
        val verdict = evaluateGate(field.context, field.isNodeSensitive)
        if (verdict != GateVerdict.ALLOWED) {
            moveTo(FsmState.EXCLUDED, verdict.name)
            return
        }
        val started =
            Session(
                id = UUID.randomUUID().toString(),
                context = field.context,
                work = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])),
            )
        session = started
        moveTo(FsmState.DEBOUNCING, verdict.name)
        restartIdleTimer()
        field.allowReading()
        requestRead(started)
    }

    private fun endSession(
        next: FsmState,
        reasonCode: String,
    ) {
        stateTimer.cancel()
        idleTimer.cancel()
        moveTo(next, reasonCode)
        session?.work?.cancel()
        session = null
    }

    private fun detach(reasonCode: String) {
        attachedField = null
        if (state != FsmState.IDLE) endSession(FsmState.IDLE, reasonCode)
    }

    /** The field stays attached, so typing on after a pause starts a new session. */
    private fun restartIdleTimer() = idleTimer.start(IDLE_LIMIT_MS) { endSession(FsmState.IDLE, "IDLE_TIMEOUT") }

    /** Preferences that only affect how matches are shown need no action here: publishing filters them anew. */
    private fun onConfigurationChanged() {
        val current = session ?: return
        // The node was inspected when the input started, and asking again would cost a call into the target app.
        val verdict = evaluateGate(current.context) { false }
        if (verdict == GateVerdict.ALLOWED) {
            moveTo(state, verdict.name)
        } else {
            endSession(FsmState.EXCLUDED, verdict.name)
        }
    }

    // Reading

    /** At most one read runs at a time. Requests that arrive meanwhile are answered together by one more read. */
    private fun requestRead(
        s: Session,
        thenCheck: CheckTrigger? = null,
    ) {
        if (s.reading || s.editing) {
            s.queuedRead = ReadRequest(thenCheck ?: s.queuedRead?.thenCheck)
            return
        }
        s.reading = true
        val revision = s.revision
        launchForSession(s, { editorBridge.readSnapshot(s.id, revision) }) { result ->
            s.reading = false
            result.fold(
                onSuccess = { fresh ->
                    // The editor may have been read before or halfway through an edit of our own.
                    val outdated = s.editing || s.revision != revision
                    if (outdated) requestRead(s, thenCheck) else onRead(s, fresh, thenCheck)
                },
                onFailure = { fail("READ_FAILED") },
            )
            runQueuedRead(s)
        }
    }

    private fun runQueuedRead(s: Session) {
        val request = s.queuedRead ?: return
        s.queuedRead = null
        requestRead(s, request.thenCheck)
    }

    private fun onRead(
        s: Session,
        fresh: TextSnapshot?,
        thenCheck: CheckTrigger?,
    ) {
        if (fresh == null) {
            moveTo(state, "READ_UNAVAILABLE")
            if (thenCheck != null) startCheck(s, thenCheck)
            return
        }
        s.mayHoldUnseenEdit = false
        val previous = s.snapshot
        val shift = previous?.let { shiftBetween(it, s.windowReachesDocumentEnd, fresh) }
        val unreadEdit = s.unreadEdit
        s.snapshot = fresh
        s.windowReachesDocumentEnd = fresh.reachesDocumentEnd()
        s.unreadEdit = null
        when {
            previous != null && shift != null -> {
                s.matches = s.matches.movedBetween(previous, fresh, shift)
                if (previous.text != fresh.text) onWindowSlid(s, fresh, afterOwnEdit = unreadEdit != null)
            }
            // The garbled text is this session's own doing: the cards must stay until the user has seen them.
            unreadEdit == EditOutcome.PARTIAL_OR_OFFSET_MISMATCH -> Unit
            else -> onTextChanged(s, fresh)
        }
        if (thenCheck != null) startCheck(s, thenCheck)
    }

    private fun onTextChanged(
        s: Session,
        fresh: TextSnapshot,
    ) {
        s.revision++
        s.matches = emptyList()
        s.undo = null
        if (fresh.text.isBlank()) {
            // The message was most likely sent, so its words must not wait in memory for the next check.
            s.lastCheck = null
            s.checkedWindow = null
        }
        val recovery = s.recoveryText
        if (recovery != null && (fresh.text.isBlank() || recovery in fresh.text)) s.recoveryText = null
        awaitCheck(s, fresh, "TEXT_CHANGED")
    }

    /** Nobody edited the text, so the cards and the undo stay, but the window may now cover text that was not checked. */
    private fun onWindowSlid(
        s: Session,
        fresh: TextSnapshot,
        afterOwnEdit: Boolean,
    ) {
        val window = WindowTrimmer.trim(fresh)
        when {
            // A running check places its matches where this text is now.
            window.text == s.checkedWindow?.text -> s.checkedWindow = window
            state == FsmState.ERROR -> Unit
            // The few characters that a correction moves into the window are not worth a request each time.
            state == FsmState.READY && afterOwnEdit -> Unit
            else -> awaitCheck(s, fresh, "WINDOW_SLID")
        }
    }

    private fun awaitCheck(
        s: Session,
        fresh: TextSnapshot,
        reasonCode: String,
    ) {
        s.checkJob?.cancel()
        stateTimer.cancel()
        s.confirmsNoMatches = false
        // Tracing every keystroke would push everything else out of the buffer.
        if (state != FsmState.DEBOUNCING) moveTo(FsmState.DEBOUNCING, reasonCode)

        val config = settings.observeRuntimeSettings().value
        if (config.checkMode == CheckMode.AUTO) {
            stateTimer.start(debounceMs(fresh, config)) {
                // The text is about to change, so it is read again once the edit is finished.
                if (s.editing) requestRead(s, CheckTrigger.AUTOMATIC) else startCheck(s, CheckTrigger.AUTOMATIC)
            }
        }
    }

    private fun debounceMs(
        snapshot: TextSnapshot,
        config: RuntimeSettings,
    ): Long {
        val beforeCaret = snapshot.text.getOrNull(snapshot.selectionStart - 1)
        val wordIsFinished = snapshot.composingStart < 0 && DELIMITERS.any { it == beforeCaret }
        return if (wordIsFinished) config.delimiterDebounceMs else config.composingDebounceMs
    }

    // Checking

    private fun startCheck(
        s: Session,
        trigger: CheckTrigger,
    ) {
        val window = s.snapshot?.let(WindowTrimmer::trim) ?: return
        stateTimer.cancel()
        s.checkJob?.cancel()
        s.checkedWindow = window
        s.matches = emptyList()
        if (!isWorthChecking(window.text, trigger)) {
            if (state != FsmState.DEBOUNCING) moveTo(FsmState.DEBOUNCING, "TEXT_TOO_SHORT")
            return
        }

        val checkId = ++s.checkId
        val revision = s.revision
        moveTo(FsmState.CHECKING, "CHECK_STARTED")
        s.checkJob =
            launchForSession(s, prepareCheck(s, window)) { result ->
                // Cancelling the job does not take back a result that is already queued.
                val outdated = state != FsmState.CHECKING || s.checkId != checkId || s.revision != revision
                if (outdated) return@launchForSession
                result.fold(
                    onSuccess = {
                        when (it) {
                            is CheckResult.Finished -> onMatchesFound(s, it, trigger)
                            is CheckResult.Failed -> onCheckError(s, it.error, trigger)
                        }
                    },
                    onFailure = { fail("CHECK_FAILED") },
                )
            }
    }

    private fun isWorthChecking(
        text: String,
        trigger: CheckTrigger,
    ): Boolean {
        val minimum =
            when (trigger) {
                CheckTrigger.AUTOMATIC -> settings.observeRuntimeSettings().value.minAutoCheckChars
                CheckTrigger.MANUAL -> 1
            }
        return text.count { !it.isWhitespace() } >= maxOf(1, minimum)
    }

    /** Captures its input now, while the session's state is still the one the result will be compared with. */
    private fun prepareCheck(
        s: Session,
        window: TrimmedWindow,
    ): suspend () -> CheckResult {
        val config = settings.observeRuntimeSettings().value
        val policy = appPolicyOf(s)
        val disabledRules = dictionaryRules.observeDisabledRules().value
        val languageOverride = s.languageOverride
        val lastCheck = s.lastCheck
        return {
            val key =
                CheckKey(
                    textHash = MessageDigest.getInstance("SHA-256").digest(window.text.toByteArray()).toList(),
                    profileKey = backendConfig.activeProfile().profileKey(),
                    language = LanguageResolver.resolve(languageOverride, policy, config.languageConfig),
                    disabledRules = disabledRules.idsFor(s.packageName),
                )
            if (key == lastCheck?.key) {
                lastCheck
            } else {
                val outcome =
                    checkPipeline.checkText(
                        windowText = window.text,
                        activePackage = s.packageName,
                        sessionLanguageOverride = languageOverride,
                        appPolicy = policy,
                        settings = config,
                        // Applied when the matches are shown, so that taking an entry back brings its matches back.
                        dictionary = emptyList(),
                        disabledRules = disabledRules,
                        ignoredKeys = emptySet(),
                    )
                when (outcome) {
                    is CheckOutcome.Success ->
                        CheckResult.Finished(key, outcome.matches, outcome.detectedLanguage)
                    is CheckOutcome.Failure -> CheckResult.Failed(outcome.error)
                    CheckOutcome.PayloadTooLarge -> CheckResult.Failed(GatewayError.PayloadTooLarge)
                }
            }
        }
    }

    private fun onMatchesFound(
        s: Session,
        result: CheckResult.Finished,
        trigger: CheckTrigger,
    ) {
        val snapshot = checkNotNull(s.snapshot)
        val windowStart = checkNotNull(s.checkedWindow).trimStartOffset
        val reused = result === s.lastCheck
        s.lastCheck = result
        s.detectedLanguage = result.detectedLanguage
        s.matches = result.matches.map { it.placedIn(snapshot, windowStart + it.windowStart) }
        // No edit is even tried without a position, so nothing later would explain why only copying is offered.
        val positionUnknown = snapshot.windowAbsoluteOffset < 0 && s.matches.isNotEmpty()
        moveTo(
            FsmState.READY,
            reasonCode = if (reused) "CHECK_REUSED" else "CHECK_FINISHED",
            httpStatus = if (reused) null else HTTP_OK,
            editOutcome = if (positionUnknown) EditOutcome.OFFSET_UNKNOWN_MINUS_ONE else null,
        )

        s.confirmsNoMatches = trigger == CheckTrigger.MANUAL && visibleMatches(s).isEmpty()
        if (s.confirmsNoMatches) stateTimer.start(ALL_CLEAR_BADGE_MS) { s.confirmsNoMatches = false }
    }

    private fun onCheckError(
        s: Session,
        error: GatewayError,
        trigger: CheckTrigger,
    ) = when (error) {
        is GatewayError.RateLimited -> {
            val seconds = error.retryAfterSeconds ?: DEFAULT_COOLDOWN_SECONDS
            fail("RATE_LIMITED", SessionUiState.Throttled(seconds), HTTP_TOO_MANY_REQUESTS)
            // Waiting is no activity, or a server that keeps throttling would keep the text in memory.
            stateTimer.start(seconds * 1_000) { requestRead(s, trigger) }
        }
        GatewayError.AuthFailed -> fail("AUTH_FAILED", SessionUiState.AuthError)
        is GatewayError.ServerError -> fail("SERVER_ERROR", httpStatus = error.code)
        GatewayError.DnsFailure -> fail("DNS_FAILURE")
        GatewayError.ConnectTimeout -> fail("CONNECT_TIMEOUT")
        GatewayError.CircuitOpen -> fail("CIRCUIT_OPEN")
        GatewayError.TlsError -> fail("TLS_ERROR", SessionUiState.OfflineError(retryable = false))
        GatewayError.RedirectBlocked -> fail("REDIRECT_BLOCKED", SessionUiState.OfflineError(retryable = false))
        GatewayError.MalformedBody -> fail("MALFORMED_BODY", SessionUiState.OfflineError(retryable = false))
        GatewayError.PayloadTooLarge -> fail("PAYLOAD_TOO_LARGE", SessionUiState.OfflineError(retryable = false))
    }

    private fun fail(
        reasonCode: String,
        errorUi: SessionUiState = SessionUiState.OfflineError(retryable = true),
        httpStatus: Int? = null,
    ) {
        val current = session
        if (current == null) {
            moveTo(state, reasonCode)
            return
        }
        stateTimer.cancel()
        current.matches = emptyList()
        current.errorUi = errorUi
        moveTo(FsmState.ERROR, reasonCode, httpStatus)
    }

    // Editing

    /** Cards and undo that outlive a move of the caret stay usable while the next check is due. */
    private fun canEdit(s: Session) =
        (state == FsmState.READY || state == FsmState.DEBOUNCING) &&
            !s.editing &&
            !s.mayHoldUnseenEdit &&
            !isReadOnly(s)

    private fun runEdit(
        s: Session,
        match: MatchProposal?,
        edit: suspend () -> EditOutcome,
        onApplied: () -> Unit,
    ) {
        s.editing = true
        launchForSession(s, edit) { result ->
            s.editing = false
            result.fold(
                onSuccess = { outcome ->
                    lastEditOutcome = outcome
                    moveTo(state, "EDIT_FINISHED", editOutcome = outcome)
                    onEditOutcome(s, match, outcome, onApplied)
                },
                onFailure = { fail("EDIT_FAILED") },
            )
            runQueuedRead(s)
        }
    }

    /** [match] is null for an undo. */
    private fun onEditOutcome(
        s: Session,
        match: MatchProposal?,
        outcome: EditOutcome,
        onApplied: () -> Unit,
    ) {
        when (outcome) {
            EditOutcome.APPLIED_VERIFIED -> {
                s.revision++
                onApplied()
            }
            EditOutcome.STALE_ABORTED -> {
                s.undo = null
                requestRead(s, CheckTrigger.MANUAL)
            }
            EditOutcome.COMPOSING_LOCKED,
            EditOutcome.SELECTION_NOT_CONFIRMED,
            EditOutcome.UNSAFE_BOUNDARY_ABORTED,
            EditOutcome.OFFSET_UNKNOWN_MINUS_ONE,
            -> s.matches = s.matches.map { if (it.id == match?.id) it.asCopyOnly() else it }
            EditOutcome.NO_OP_IGNORED -> makeReadOnly(s)
            EditOutcome.PARTIAL_OR_OFFSET_MISMATCH -> {
                s.revision++
                makeReadOnly(s)
                s.recoveryText = s.snapshot?.text
                s.unreadEdit = outcome
                requestRead(s)
            }
            EditOutcome.SURROUNDING_TEXT_NULL -> Unit
            EditOutcome.CONNECTION_LOST -> {
                s.revision++
                s.mayHoldUnseenEdit = true
                requestRead(s)
            }
        }
    }

    private fun makeReadOnly(s: Session) {
        s.readOnly = true
        s.undo = null
    }

    // Presentation

    private fun uiStateOf(s: Session): SessionUiState =
        when (state) {
            FsmState.IDLE, FsmState.EXCLUDED -> SessionUiState.Hidden
            FsmState.DEBOUNCING -> waitingUi(s)
            FsmState.CHECKING -> SessionUiState.Checking
            FsmState.READY -> readyUi(s)
            FsmState.ERROR -> s.errorUi
        }

    private fun waitingUi(s: Session): SessionUiState {
        val window = s.snapshot?.let(WindowTrimmer::trim)
        val prompts =
            window != null &&
                settings.observeRuntimeSettings().value.checkMode == CheckMode.MANUAL &&
                isWorthChecking(window.text, CheckTrigger.AUTOMATIC)
        // Cards and undo outlive a move of the caret, and the only copy of the user's draft outlives even an edit.
        val kept = readyUi(s)
        return if (kept == SessionUiState.Hidden && prompts) SessionUiState.ManualPrompt else kept
    }

    private fun readyUi(s: Session): SessionUiState {
        val matches = visibleMatches(s)
        val policy = appPolicyOf(s)
        val languageConfig = settings.observeRuntimeSettings().value.languageConfig
        val language = LanguageResolver.resolve(s.languageOverride, policy, languageConfig).language
        val languageOptions = LanguageResolver.languageOptions(s.languageOverride, policy, languageConfig)
        val readOnly = isReadOnly(s)
        val undoAvailable = !readOnly && isUndoWithinReach(s)
        return when {
            readOnly && (matches.isNotEmpty() || s.recoveryText != null) ->
                SessionUiState.ReadOnlyFallback(matches, language, languageOptions, s.recoveryText)
            matches.isNotEmpty() -> SessionUiState.Ready(matches, language, languageOptions, undoAvailable)
            undoAvailable || s.confirmsNoMatches -> SessionUiState.AllClear(undoAvailable)
            else -> SessionUiState.Hidden
        }
    }

    private fun isUndoWithinReach(s: Session): Boolean {
        val undo = s.undo ?: return false
        val snapshot = s.snapshot ?: return false
        val end = undo.absStart + undo.replacementText.length
        return MatchVerifier.findBlocker(undo.replacementText, undo.absStart, end, snapshot) == null
    }

    private fun isReadOnly(s: Session): Boolean {
        val snapshot = s.snapshot
        val offsetUnknown = snapshot != null && snapshot.windowAbsoluteOffset < 0
        return s.readOnly || offsetUnknown || appPolicyOf(s)?.forceReadOnly == true
    }

    private fun visibleMatches(s: Session): List<MatchProposal> {
        val languageConfig = settings.observeRuntimeSettings().value.languageConfig
        val language = LanguageResolver.resolve(s.languageOverride, appPolicyOf(s), languageConfig).language
        return MatchPostProcessor.filter(
            matches = s.matches,
            dictionary = dictionaryRules.observeDictionary().value,
            disabledRules = dictionaryRules.observeDisabledRules().value,
            ignoredKeys = s.ignoredKeys,
            activePackage = s.packageName,
            languages = setOfNotNull(language, s.detectedLanguage),
        )
    }

    private fun appPolicyOf(s: Session): AppPolicyEntry? = appPolicies.observePolicies().value[s.packageName]

    // Work outside the state-owning coroutine

    /** Runs [work] until the session ends. [onDone] never sees a result of an ended session. */
    private fun <T> launchForSession(
        s: Session,
        work: suspend () -> T,
        onDone: (Result<T>) -> Unit,
    ): Job = s.work.launchWork(work) { if (session === s) onDone(it) }

    /** Not tied to the session: leaving the field right after the tap must not lose the user's choice. */
    private fun persist(write: suspend () -> Unit) {
        scope.launchWork(write) {
            if (it.isFailure) {
                moveTo(state, "SAVE_FAILED")
                onSaveFailed()
            }
        }
    }

    private fun <T> CoroutineScope.launchWork(
        work: suspend () -> T,
        onDone: (Result<T>) -> Unit,
    ): Job =
        launch(dispatcher) {
            val result =
                try {
                    Result.success(work())
                } catch (e: Exception) {
                    // Rethrows our own cancellation. A timeout that leaks out of a port is a failure like any other.
                    currentCoroutineContext().ensureActive()
                    Result.failure(e)
                }
            post { onDone(result) }
        }

    private inner class Timer {
        private var job: Job? = null

        fun start(
            delayMs: Long,
            action: () -> Unit,
        ) {
            cancel()
            job =
                scope.launch(dispatcher) {
                    delay(delayMs)
                    val started = coroutineContext.job
                    // Cancelling cannot take back a command that is already in the queue.
                    post { if (job === started) action() }
                }
        }

        fun cancel() {
            job?.cancel()
            job = null
        }
    }

    /** Outlives the sessions in a field, so it holds no text. */
    private class AttachedField(
        val context: InputContext,
        val allowReading: () -> Unit,
        val isNodeSensitive: () -> Boolean,
    ) {
        var dismissed = false
    }

    private class Session(
        val id: String,
        val context: InputContext,
        val work: CoroutineScope,
    ) {
        val packageName = context.packageName.orEmpty()
        var revision = 0L
        var snapshot: TextSnapshot? = null

        /** Remembered from the read, because an edit of our own changes the length of the text in [snapshot]. */
        var windowReachesDocumentEnd = false

        var reading = false
        var queuedRead: ReadRequest? = null

        var checkId = 0L
        var checkJob: Job? = null
        var checkedWindow: TrimmedWindow? = null
        var lastCheck: CheckResult.Finished? = null
        var languageOverride: String? = null
        var errorUi: SessionUiState = SessionUiState.Hidden

        /** Before the user's preferences are applied. */
        var matches = emptyList<MatchProposal>()
        var detectedLanguage: String? = null
        var ignoredKeys = emptySet<IgnoredMatchKey>()
        var confirmsNoMatches = false

        var editing = false
        var undo: UndoSnapshot? = null
        var recoveryText: String? = null
        var readOnly = false

        /** Set until the text has been read again after an edit of our own that changed it. */
        var unreadEdit: EditOutcome? = null

        /** The connection broke during an edit. Until the text is read, a second tap could apply the same edit twice. */
        var mayHoldUnseenEdit = false
    }

    private class ReadRequest(
        val thenCheck: CheckTrigger?,
    )

    /** A [MANUAL] check answers a tap, so it accepts text of any length and says so when there is nothing to correct. */
    private enum class CheckTrigger { AUTOMATIC, MANUAL }

    /** Everything a result depends on. Only a hash of the text, because a key outlives the text that it was made from. */
    private data class CheckKey(
        val textHash: List<Byte>,
        val profileKey: String,
        val language: ResolvedLanguage,
        val disabledRules: Set<String>,
    )

    private sealed interface CheckResult {
        /** [matches] are relative to the text that was sent, which may lie elsewhere in a later window. */
        class Finished(
            val key: CheckKey,
            val matches: List<MatchProposal>,
            val detectedLanguage: String?,
        ) : CheckResult

        class Failed(
            val error: GatewayError,
        ) : CheckResult
    }

    private companion object {
        const val IDLE_LIMIT_MS = 60_000L
        const val ALL_CLEAR_BADGE_MS = 1_500L
        const val DEFAULT_COOLDOWN_SECONDS = 60L
        const val DELIMITERS = ".?!,\n "
        const val HTTP_OK = 200
        const val HTTP_TOO_MANY_REQUESTS = 429

        /**
         * How far the text moved within the window, or null when somebody edited it. In a document longer than the window,
         * the window follows the caret, so its text also changes when nobody edits.
         */
        fun shiftBetween(
            previous: TextSnapshot,
            previousReachesDocumentEnd: Boolean,
            fresh: TextSnapshot,
        ): Int? {
            if (previous.text == fresh.text) return 0
            if (previous.windowAbsoluteOffset < 0 || fresh.windowAbsoluteOffset < 0) return null

            val shift = previous.windowAbsoluteOffset - fresh.windowAbsoluteOffset
            val previousEnd = previous.text.length + shift
            val freshEnd = fresh.text.length
            // Text added or removed at the end of the document lies outside the part that both windows cover.
            val documentEndMoved =
                (previousReachesDocumentEnd && freshEnd > previousEnd) ||
                    (fresh.reachesDocumentEnd() && freshEnd < previousEnd)
            val start = maxOf(0, shift)
            val end = minOf(previousEnd, freshEnd)
            val overlapIsSame =
                start < end && fresh.text.regionMatches(start, previous.text, start - shift, end - start)
            return shift.takeIf { overlapIsSame && !documentEndMoved }
        }

        /** Matches that the new window no longer covers are dropped. */
        fun List<MatchProposal>.movedBetween(
            from: TextSnapshot,
            to: TextSnapshot,
            shift: Int,
        ): List<MatchProposal> =
            filter { to.text.startsWith(it.originalText, it.windowStart + shift) }.map {
                val moved = it.placedIn(to, it.windowStart + shift)
                val copyOnly = it.absStart == null && from.windowAbsoluteOffset >= 0
                if (copyOnly) moved.asCopyOnly() else moved
            }

        fun MatchProposal.placedIn(
            snapshot: TextSnapshot,
            start: Int,
        ): MatchProposal {
            val end = start + originalText.length
            val offset = snapshot.windowAbsoluteOffset.takeIf { it >= 0 }
            return copy(
                id = "$ruleId:$start:$end",
                windowStart = start,
                windowEnd = end,
                absStart = offset?.plus(start),
                absEnd = offset?.plus(end),
            ).withContextFrom(snapshot.text)
        }

        fun MatchProposal.asCopyOnly() = copy(absStart = null, absEnd = null)
    }
}
