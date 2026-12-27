# LanguageTool Android System-Wide Writing Assistant

*   **Author:** clementpoiret
*   **Status:** Approved
*   **Date:** 2026-12-27

--------------------------------------------------------------------------------

## Overview

LTAndroid is an open-source, sideloaded Android 13+ (`minSdk = 33`) writing assistant that runs LanguageTool grammar and spelling checks across messaging, note-taking, and web apps without replacing the user's software keyboard (such as Gboard or SwiftKey). Users configure their own LanguageTool backend—either a LanguageTool Premium account (`username` + `apiKey`) or a self-hosted LanguageTool server—rather than using a shared third-party proxy or the rate-limited free public endpoint.

The application combines two Android integration surfaces sharing one LanguageTool client, policy engine, and Material Design 3 interface:

1.  **IME-session-driven `AccessibilityService` with `AccessibilityInputConnection` (`FLAG_INPUT_METHOD_EDITOR`):** Reads text around the active cursor in explicitly allowlisted apps, inspects field sensitivity metadata (`EditorInfo` and focused `AccessibilityNodeInfo`), surfaces issues through a repositionable Material Design 3 floating pill and non-focus-stealing correction card, applies verified in-place span replacements where supported, and falls back to 1-tap copy on editors that reject direct edits.
2.  **`ACTION_PROCESS_TEXT` text-selection companion:** Registers a text-selection menu action ("Check with LanguageTool") available in any app exposing Android's text-selection menu, operating even when the `AccessibilityService` is paused or disabled.

Typed text and check results remain in volatile RAM only, with strong references released for garbage collection (GC) on field exit and zero remote telemetry. Persistent local storage holds user preferences, per-app allowlist and behavior policies, disabled rule IDs, encrypted backend credentials, and an on-device personal dictionary.

## The Problem

Android users seeking grammar and style checking powered by LanguageTool face three gaps:

1.  **System spellchecking has narrow scope and inconsistent coverage:** Android's `SpellCheckerService` primarily targets standard `TextView`/`EditText` integrations, behaves inconsistently across custom toolkits (Jetpack Compose, React Native, Chromium/WebView, Flutter) and OEM builds, and provides neither multi-word grammar explanation cards nor custom LanguageTool rule controls.
2.  **Existing writing assistants impose privacy or keyboard constraints:** Commercial overlays require proprietary cloud accounts and telemetry; keyboard-based alternatives require abandoning Gboard or SwiftKey (losing preferred swipe typing, voice dictation, and multilingual layouts); and pre-Android-13 accessibility tools relying on `ACTION_SET_TEXT` or clipboard pasting strip rich-text formatting, overwrite the user's clipboard, and fail inconsistently in modern editors.
3.  **Direct overlay-to-API designs degrade mobile editing:** Per-character inline underlines lack character screen rectangles in WebViews and Flutter and detach during scrolling; fixed-interval typing timers exhaust LanguageTool quotas and cellular battery; broad allowlists expose passwords, incognito browser tabs, and financial fields; and focus-stealing overlays dismiss the keyboard and drop the active input session before a user can apply a fix.

This design addresses these gaps by targeting Android 13+ (`AccessibilityInputConnection`), replacing inline underlines with a non-focus-stealing Material Design 3 floating pill and correction card, enforcing a pre/post-verified three-tier replacement contract (verified in-place edit -> 1-tap copy fallback -> `ACTION_PROCESS_TEXT`), requiring an explicit opt-in app allowlist backed by non-overridable OS field exclusions, and scoping backends to user-owned LanguageTool Premium or self-hosted servers.

## Goals

*   **Keyboard-agnostic cross-app coverage with verified writes:** Check text across target messaging apps (Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages), note apps, and web editors without replacing Gboard or SwiftKey. Every in-place replacement runs pre-write anchor checks and post-write read-back verification, degrading automatically to 1-tap copy or `ACTION_PROCESS_TEXT` on incompatible editors.
*   **Non-focus-stealing Material Design 3 interaction:** Present check status and corrections through a draggable, edge-snapping floating pill (hidden on empty fields) and expandable card anchored above the soft keyboard. Avoid layout-dependent view-tree scraping, keep the pill repositionable or dismissible when overlapping controls, and provide 1-step volatile Undo.
*   **User-supplied LanguageTool backend:** Support LanguageTool Premium (`https://api.languagetoolplus.com` with encrypted `username` + `apiKey`) and self-hosted `/v2/check` servers (LAN, Tailscale/WireGuard VPN, reverse-proxy subpaths, optional Basic/Bearer/custom header auth, and Android system/user CAs) with explicit first-run setup and zero fallback between profiles.
*   **Local-only privacy boundary and zero remote telemetry:** Hold typed text and responses in volatile RAM only (releasing strong references on field exit, screen off, service unbind, and idle timeout) with zero HTTP disk caching, zero credential backup, zero outbound analytics or crash reporting, an explicit opt-in app allowlist (new installs default to disabled), non-overridable field, incognito, keyboard, and password-manager exclusions, and a 1-tap Quick Settings pause tile.
*   **Profile-aware network pacing and multilingual control:** Limit traffic via boundary-snapped cursor-window checking (`<= 4,000` UTF-16 code units), last-snapshot deduplication, in-flight cancellation on renewed typing, reactive `HTTP 429` backoff, local personal-dictionary filtering, LanguageTool `data` markup masking, and configurable multilingual settings with an inline card language switcher.
*   **Structured PII-free local diagnostics and three-tier verification:** Expose metadata-only diagnostics through an in-RAM trace buffer, `AccessibilityService.dump()` (`adb shell dumpsys`), and a single-request "Test Connection" probe, verified by JVM unit tests, a local-mock emulator harness, and a physical-device ADB smoke matrix with Gboard active.

## Non-Goals

*   **Guaranteed 100% in-place text mutation on every app:** Custom editors that report neither a text offset (`offset == -1`) nor their selection, or that ignore `AccessibilityInputConnection` writes, are served via 1-tap copy fallback or `ACTION_PROCESS_TEXT`, not app-specific workarounds.
*   **Built-in Free public LanguageTool cloud tier (`api.languagetool.org`):** Excluded due to IP-scoped carrier CGNAT `HTTP 429` collisions, LanguageTool public API automated-traffic guidelines, and 20-requests/minute throttling complexity.
*   **"Select All" bulk app enablement or automatic regional banking detection:** Excluded because Android exposes no finance or banking app category; users explicitly opt in to each app they write in.
*   **Custom in-app TLS certificate management or programmatic VPN enforcement:** Self-hosted users rely on Android's native system/user CA store and manage their own LAN/VPN security, supported by in-app warnings recommending HTTPS, Tailscale, or WireGuard.
*   **Android 12 and older (`API < 33`):** Excluded to avoid maintaining destructive `ACTION_SET_TEXT` and clipboard-paste mutation fallbacks.
*   **Per-character inline squiggly underlines and `SpellCheckerService`:** Excluded due to missing character coordinates in WebViews/Flutter, scroll-lag detachment, visual collision with keyboard spellcheck lines, and inconsistent OEM behavior.
*   **Building or forking an Android software keyboard (IME):** Out of scope for this project; users keep their existing keyboard.
*   **Google Play Store distribution compliance for `AccessibilityService`:** The app targets open-source sideloaded distribution.
*   **Cloud personal dictionary sync (`/v2/words`), remote telemetry, or Work Profile / Android 15 Private Space cross-profile injection:** Excluded to preserve the local-only privacy boundary and platform isolation guarantees.

## Critical User Journeys (CUJs)

### CUJ 1: First-Run Onboarding, Backend Configuration & Sideloaded Service Setup

*   **Given:** A user sideloads the APK onto an Android 13+ device for the first time with no configured backend and the accessibility service disabled.
*   **When:** The user opens LTAndroid, selects either LanguageTool Premium (entering account email/username and API key) or Self-Hosted Server (entering base URL and optional reverse-proxy auth), runs "Test Connection" to verify reachability, enables desired writing apps in the opt-in allowlist, and follows the two-pass Restricted Settings setup guide to enable the accessibility service.
*   **Then:** Credentials are stored encrypted locally (excluded from backups), the service binds to the OS input session hook, and checking activates only inside explicitly allowlisted apps. Until backend setup completes, zero text is read and zero network requests are sent.

### CUJ 2: Verified In-Place Replacement in an Allowlisted Messaging App (Tier A)

*   **Given:** The service is active, the user has allowlisted Signal and WhatsApp, and Gboard is open in a chat thread.
*   **When:** The user types a message containing a spelling or grammar error, pauses briefly (including at the end of a draft while Gboard still underlines the final word), taps the edge-snapping floating pill showing the issue count, reviews the highlighted context snippet in the expanded Material Design 3 card, and taps a suggested replacement.
*   **Then:** Opening the card keeps focus in the chat input and leaves Gboard open. The service verifies the live text span, applies the replacement, confirms the edit on read-back, updates remaining card match offsets locally, and exposes a 1-tap Undo button (showing a brief checkmark badge if the final issue was resolved). When the user sends the message or leaves the chat, the overlay detaches and strong references to text and matches are released for GC.

### CUJ 3: Graceful Degradation to 1-Tap Copy Fallback (Tier B)

*   **Given:** The user enables an app with a custom editor whose input connection reveals no document position (neither a text offset nor its selection) or rejects direct writes during verification.
*   **When:** LanguageTool returns matches and the user opens the floating correction card.
*   **Then:** The card suppresses unverified in-place replacement, displays each issue with context and a 1-tap "Copy fix" button (plus a per-app toggle to stay read-only), and records the PII-free fallback reason in local diagnostics.

### CUJ 4: Checking Text Without the Accessibility Service (`ACTION_PROCESS_TEXT`, Tier C)

*   **Given:** The user paused or disabled the accessibility service (for example, while using a banking app) or is editing text in a non-allowlisted app.
*   **When:** The user highlights a draft paragraph in any app exposing Android's text-selection menu, chooses "Check with LanguageTool", applies suggestions inside the shared Material Design 3 correction sheet, and taps "Replace".
*   **Then:** The text is checked against the configured backend and local personal dictionary (showing a clear size-limit message if the selection exceeds the backend cap), the revised text replaces the selection (or copies to clipboard if the host field is read-only), and closing the sheet releases strong references to the text for GC.

### CUJ 5: Sensitive Field Protection & Banking App Coexistence

*   **Given:** The user has allowlisted a browser (Chrome) and messaging apps (Signal, WhatsApp).
*   **When:** The user focuses a password or PIN field, an incognito browser tab, a Signal chat with Incognito Keyboard enabled, or a password manager, or uses the Quick Settings tile before opening a banking app with accessibility anti-fraud checks.
*   **Then:** The input policy gate refuses to read or transmit text, keeps the overlay detached, and records a PII-free exclusion verdict visible in Diagnostics so the user can see why checking paused (including for Signal's Incognito Keyboard). Tapping the Quick Settings tile pauses checking in one tap; long-pressing opens the app's Service Controls & Diagnostics screen with a 1-tap button to open system Accessibility Settings when a banking app requires full service deactivation.

### CUJ 6: Multilingual Switching, Personal Dictionary & Offline/Quota Resilience

*   **Given:** The user writes in English and French across WhatsApp and Discord using a self-hosted Tailscale server or a LanguageTool Premium account.
*   **When:** The user taps an inline language chip in the expanded card to switch the active session language, taps "Add to dictionary" on a contact name or jargon term, taps the pill manually on an error-free draft, or loses connectivity to a self-hosted server after leaving Wi-Fi/VPN.
*   **Then:** Switching language re-checks the current cursor window for that session; adding a word hides matching spelling flags locally in memory without a network round-trip and persists the word on-device; a manual check with zero issues displays a brief 1.5-second checkmark confirmation; and an unreachable self-hosted server fails fast into an offline pill status without stalling typing or falling back to any other endpoint.

## Technical Plan (Architecture)

### 1. Permanent Identity, Multi-Module Layout & Manual DI

To preserve `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` compatibility across same-key in-place upgrades, permanent Android identifiers are fixed before v0.1:

*   **`applicationId`:** `io.github.clementpoiret.ltandroid` (non-release side-by-side variants append `.debug` and `.beta` via `applicationIdSuffix`).
*   **Root Kotlin package:** `io.github.clementpoiret.ltandroid`.
*   **Fixed `AccessibilityService` entry-point FQCN:** `io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService` (a thin delegate shell so internal packages can refactor freely).

The project uses a **multi-module Gradle workspace** with **manual constructor injection** (`AppContainer` instantiated in `LTAndroidApplication`) and zero KSP/Hilt annotation processing. Pure-JVM `:session-core` owns shared value types (`BackendProfile`, `BackendCredentials`, `LanguageConfig`, `GatewayError`) and inward-pointing port interfaces (`LanguageToolGateway`, `BackendConfigPort`, `EditorBridgePort`, `DictionaryRulePort`, `AppPolicyPort`, `SettingsPort`) so `:storage-local` never depends on `:lt-transport` or OkHttp:

```mermaid
flowchart TD
    app[":app (Android Application)\nLTAndroidAccessibilityService | ProcessTextActivity\nPauseQuickSettingsTileService | OverlayHost (MD3)\nMainActivity UI | ServiceDiagnosticsDumper | AppContainer"]
    bridge[":editor-bridge (Android Library)\nAccessibilityInputBridge\nSystemContextInspector"]
    storage[":storage-local (Android Library)\nSettingsStore (DataStore JSON)\nCredentialStore (Tink AEAD)\nLtLocalDatabase (SQLiteOpenHelper)"]
    session[":session-core (Pure JVM)\nDomain Models & Ports | SessionController (6-state FSM)\nCheckPipeline | WindowTrimmer | MarkupMasker\nWordNormalizer | MatchPostProcessor | LanguageResolver"]
    policy[":policy-engine (Pure JVM)\nInputPolicyEngine\nSemantic InputContext & GateVerdict"]
    transport[":lt-transport (Pure JVM)\nLanguageToolClient (OkHttp)\nTransportCircuitBreaker | Wire DTOs"]
    harness[":test-harness (Standalone Test APK)\nEditText | NoOffsetEditText\nCompose BasicTextField | WebView"]

    app --> bridge
    app --> storage
    app --> session
    app --> policy
    app --> transport
    bridge --> session
    bridge --> policy
    transport --> session
    session --> policy
    storage --> session
    storage --> policy
```

**Target Development Environment (`devenv.nix`):** Target provisioning replaces the baseline `devenv.nix` template (`pkgs.git` and placeholder `hello` script) with a hybrid Nix setup pinned to **JDK 17 + Gradle 8.11.1 + AGP 8.9.1 + Kotlin 2.1.21**:

*   Enable `allow_unfree: true` in `devenv.yaml` and instantiate an unfree, Android-license-accepted Nixpkgs set inside `devenv.nix` (`allowUnfree = true; android_sdk.accept_license = true;`), binding `androidTools = (androidPkgs.androidenv.composeAndroidPackages { cmdLineToolsVersion = "13.0"; buildToolsVersions = [ "35.0.0" ]; platformVersions = []; includeEmulator = false; includeSystemImages = false; includeNDK = false; }).androidsdk;` to supply Nix-patched `aapt2` (exported via `GRADLE_OPTS="-Dorg.gradle.project.android.aapt2FromMavenOverride=..."`) and Nix-pinned `sdkmanager`/`avdmanager` via `devenv` scripts (never placing `androidTools` in `packages`, keeping Nix `adb` off `PATH`).
*   Wrap FHS-linked `$ANDROID_HOME/platform-tools/adb` and `$ANDROID_HOME/emulator/emulator` binaries inside a concrete `buildFHSEnv` wrapper (`android-fhs`) exposed through `devenv` scripts (`android-fhs -c 'exec "$ANDROID_HOME/..." "$@"' -- "$@"`) so NixOS executes writable-SDK tools without dynamic-linker failures and without duplicate `adb` binaries on `PATH`.
*   Export `$HOME`-relative `ANDROID_HOME`, `ANDROID_AVD_HOME`, and `GRADLE_USER_HOME` inside `enterShell` (compatible with pure `use devenv` evaluation) pointing outside synced workspace folders (such as `~/Sync`). Non-NixOS contributors build with any standard JDK 17 and `ANDROID_HOME` setup.

### 2. IME-Session-Driven Lifecycle & 6-State Session FSM (`:session-core`)

To avoid global accessibility event wakeups and Chromium/React Native scroll frame drops, `LTAndroidAccessibilityService` does not subscribe to `TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_VIEW_TEXT_CHANGED`, or `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`:

1.  **Dormant vs. Active `AccessibilityServiceInfo` Profiles:** Whenever the backend is `Unconfigured`, credentials are missing/corrupted, the app is globally paused, crash-circuit-open, or the allowlist is empty, the service calls `setServiceInfo()` with a **Dormant Profile** (clearing `FLAG_INPUT_METHOD_EDITOR` and `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`, `eventTypes = 0`, `packageNames = arrayOf(packageName)`) so `system_server` unbinds the IME hook while keeping the service enabled for 1-tap Quick Settings resume. Resuming waits until an app window has the focus, because input that starts behind the open Quick Settings never reaches its field. In **Active Profile**, the service sets `FLAG_INPUT_METHOD_EDITOR | FLAG_RETRIEVE_INTERACTIVE_WINDOWS` and **`packageNames = null`** (required because AOSP drops `TYPE_WINDOWS_CHANGED` events—whose `packageName` is `null`—whenever `packageNames` is non-empty), relying on an O(1) in-memory `EditorInfo.packageName` allowlist check at the top of `onStartInput`.
2.  **Session-Scoped Window Tracking:** While an allowlisted input session is attached, the service enables `TYPE_WINDOWS_CHANGED` (clearing `eventTypes = 0` on return to `IDLE`) to track IME open, close, and resize geometry for `OverlayHost`.
3.  **Text-Change Detection Pipeline:** Typing observation hooks `android.accessibilityservice.InputMethod.onUpdateSelection`—including `candidatesStart`/`candidatesEnd` transitions so same-length Gboard autocorrect commits trigger a re-read—and schedules a debounced `getSurroundingText()` read using a **single-flight `AtomicBoolean` + `pendingReread` coalescing gate on `Dispatchers.IO`** (`withTimeoutOrNull(200)`), ensuring at most one IO thread ever blocks on a hung target app and preventing main-thread ANRs. Comparing `SHA-256` hashes distinguishes real edits and chat-thread buffer swaps from pure cursor movement.
4.  **6-State Single-Writer FSM (`SessionController`) & Stateless `CheckPipeline`:** Ambient input events funnel into a single-writer coroutine actor keyed by `(sessionId, checkId, documentRevision)`. Any edit, buffer clear (message sent), or chat swap increments `documentRevision` and cancels in-flight HTTP calls (`Call.cancel()`), discarding stale responses. Stateless checking (`MarkupMasker` + `LanguageToolGateway` + `MatchPostProcessor`) lives in **`CheckPipeline`**, shared directly with `ProcessTextActivity` without touching the ambient `SessionController` singleton:

```mermaid
flowchart TD
    Idle["Idle (Hidden)"]
    Excluded["Excluded (Hidden)"]
    Debouncing["Debouncing (Hidden or ManualPrompt)"]
    Checking["Checking (Checking)"]
    Ready["Ready (Ready, AllClear, or ReadOnlyFallback)"]
    Error["Error (OfflineError, AuthError, or Throttled)"]

    Idle -->|"onStartInput + Policy DENY"| Excluded
    Idle -->|"onStartInput + Policy ALLOW"| Debouncing
    Debouncing -->|"debounce elapsed or pill tap"| Checking
    Checking -->|"HTTP 200 (matches filtered)"| Ready
    Checking -->|"GatewayError / HTTP 429"| Error
    Ready -->|"apply verified fix (shift offsets)"| Ready
    Ready -->|"text changed (rev++, cancel)"| Debouncing
    Checking -->|"text changed (rev++, cancel)"| Debouncing
    Error -->|"text changed or retry tap"| Debouncing
    Debouncing -->|"pill swipe-dismiss (cancel + release)"| Excluded
    Checking -->|"pill swipe-dismiss (cancel + release)"| Excluded
    Ready -->|"pill swipe-dismiss (release)"| Excluded
    Excluded -->|"onFinishInput / SCREEN_OFF / unbind"| Idle
    Debouncing -->|"onFinishInput / SCREEN_OFF / unbind / 60s idle"| Idle
    Checking -->|"onFinishInput / SCREEN_OFF / unbind / 60s idle"| Idle
    Ready -->|"onFinishInput / SCREEN_OFF / unbind / 60s idle"| Idle
    Error -->|"onFinishInput / SCREEN_OFF / unbind / 60s idle"| Idle
```

**Volatile-RAM Reference Release Contract:** Returning to `Idle` (or swipe-dismissing to `Excluded`) cancels in-flight calls, drops strong references to text snapshots, last-check hashes, match lists, and the 1-step Undo buffer, detaches the overlay view, and disposes the Compose hierarchy. Because ART/JVM `String` instances are immutable and garbage-collected, privacy documentation describes this as zero disk persistence with immediate strong-reference release for GC rather than cryptographic heap zeroization.

### 3. Transactional Editor Bridge & Tiered Replacement (`:editor-bridge`)

Because `android.accessibilityservice.InputMethod.AccessibilityInputConnection` exposes only 9 methods (`clearMetaKeyStates`, `commitText`, `deleteSurroundingText`, `getCursorCapsMode`, `getSurroundingText`, `performContextMenuAction`, `performEditorAction`, `sendKeyEvent`, `setSelection` — notably **not** `replaceText`, which exists only on full-IME `InputConnection`) and executes mutating Binder IPCs asynchronously returning `void`, `:editor-bridge` enforces a single unified API 33–35 **pre/post-verified replacement protocol with automatic read-only fallback**:

*   **Canonical Boundary-Snapped Buffer & Window-Relative Coordinates:** Read text via `getSurroundingText(2000, 2000, 0)` through the single-flight `Dispatchers.IO` gate (never `GET_TEXT_WITH_STYLES`). Never mix `AccessibilityNodeInfo.getText()` indices with `AccessibilityInputConnection` offsets. `AccessibilityInputBridge` converts document-absolute `onUpdateSelection` composing indices into window-relative coordinates (`docIndex - windowAbsoluteOffset`, or `-1` when outside the window or when `windowAbsoluteOffset == -1`) so all indices inside `TextSnapshot` share one consistent window-relative coordinate base. Compose and Chromium editors report `offset == -1`, which is the default of `InputConnection.getSurroundingText()`, but do report their absolute selection (`EditorInfo.initialSelStart`/`initialSelEnd`, then `onUpdateSelection`). For them a window with less text before the caret than requested starts at the beginning of the document. For any other window the bridge derives `windowAbsoluteOffset` as the reported selection start minus the selection start within the window, provided that the reported selection did not change during the read; it stays `-1` only when the editor reports no selection either. When `windowAbsoluteOffset > 0`, `WindowTrimmer` trims the leading partial paragraph up to the first `\n` (clamped so `trimStartOffset <= selectionStart`); when `text.length - selectionEnd >= 2000`, it trims after the last `\n` (`trimEndOffset >= selectionEnd`), falling back to sentence/whitespace boundaries in >4,000-char single-paragraph blocks.
*   **Composition-Aware Debounce:** Use a `600 ms` idle delay after whitespace or punctuation delimiters (`.?!,\n `) and a `1,200 ms` idle delay while an active composing span (`composingStart != -1`) is present, so mid-keystroke tokens are not checked early while paused trailing-word typos (`"I will send teh"`) are still checked.
*   **Pre-Write Verification & Selection-Confirmed Write Path:** Immediately before writing on user tap, re-read `getSurroundingText()` via the single-flight gate and verify `SurroundingText != null` (`SURROUNDING_TEXT_NULL`), a reported or derived `windowAbsoluteOffset != -1` (`OFFSET_UNKNOWN_MINUS_ONE`), safe UTF-16 surrogate/`\uFFFC` boundaries (`UNSAFE_BOUNDARY_ABORTED`), and verbatim substring match at `[absStart, absEnd)` (`STALE_ABORTED` on any shift). Then execute under `mutationEpoch` (suppressing self-triggered selection callbacks for 300 ms):
    1.  **Exact composing word or no composing overlap:** Call `setSelection(absStart, absEnd)`, await `onUpdateSelection` within 150 ms, and read back that the selection sits at `[absStart, absEnd)` and holds exactly the original text (`SELECTION_NOT_CONFIRMED` otherwise, with nothing written). Then call `commitText(replacement, 1, null)`. The composing word needs the selection too: `AccessibilityInputConnection.commitText` finishes the composition first, so committing directly inserts the replacement next to the word (`"tehthe"`) instead of replacing it. Comparing the selected text also guards derived offsets.
    2.  **Partial composing overlap:** Abort before writing and degrade that item to Tier B 1-tap copy (`COMPOSING_LOCKED`).
*   **Post-Write Verification, Caret Restoration & 1-Step Undo:** Wait a 50 ms settling interval and read back surrounding text, repeatedly until it shows the replacement. How long this may take depends on the last answer: 250 ms if the text is something else, 1 s if it is still the old text, and 5 s if the editor does not answer at all. Web pages stay silent or show their old state for several hundred milliseconds while they draw, and neither contradicts anything. For the same reason, reading the text and confirming the selection before the write may take up to 1 s each, while an editor that shows any other selection is refused at once. Editors without an offset report the caret late as well, so after its own commands the bridge locates the text by where the command puts the selection, and compares the whole window. Classify into `EditOutcome`: `APPLIED_VERIFIED`, `STALE_ABORTED`, `SURROUNDING_TEXT_NULL`, `OFFSET_UNKNOWN_MINUS_ONE`, `UNSAFE_BOUNDARY_ABORTED`, `SELECTION_NOT_CONFIRMED`, `COMPOSING_LOCKED`, `NO_OP_IGNORED`, `PARTIAL_OR_OFFSET_MISMATCH`, or `CONNECTION_LOST`.
    *   On `APPLIED_VERIFIED`: restore the caret (`originalCaret + delta` when the replaced span was upstream of the caret; `originalCaret` when downstream; `absStart + replacement.length` when `originalCaret` was strictly inside `(absStart, absEnd)`); drop overlapping card matches (half-open `[start, end)`); shift remaining downstream `windowStart`/`windowEnd` and `absStart`/`absEnd` offsets by `delta = replacement.length - original.length`; and retain a single volatile `UndoSnapshot` for 1-tap Undo (cleared on next external edit or session exit; applying Undo triggers an immediate re-check).
    *   On `PARTIAL_OR_OFFSET_MISMATCH`: downgrade the session to Tier B and expose a 1-tap "Copy original text" recovery action from the pre-edit snapshot.
*   **Three Capability Tiers:**
    *   **Tier A (Verified In-Place Replacement):** Default for allowlisted apps passing verification.
    *   **Tier B (Read-Only Card + 1-Tap Copy Fallback):** Activated immediately on card render when `windowAbsoluteOffset == -1`, neither reported nor derivable (using `windowStart`/`windowEnd` with `absStart = null`/`absEnd = null`), after `NO_OP_IGNORED`/`PARTIAL_OR_OFFSET_MISMATCH`, or persistently via per-app `forceReadOnly`.
    *   **Tier C (`ACTION_PROCESS_TEXT` Companion):** `ProcessTextActivity` reads `intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()`, calls stateless `CheckPipeline` (60,000-code-unit cap / `HTTP 413` inline error; finishes `RESULT_CANCELED` on null/blank input; prompts setup when unconfigured or credentials corrupted), renders `CorrectionCardContent` with local draft editing and inline language re-check chips, shows `"No issues found"` (`"Done"` returning `RESULT_CANCELED` when unchanged) on zero-match checks, and returns revised text via `setResult(RESULT_OK, ...)` on `"Replace"` (or copies via `ClipboardManager` when `EXTRA_PROCESS_TEXT_READONLY == true`).
*   **Initial Empirical Spike:** Validated via a debug-only `DebugSpikeHook` invoked through `LTAndroidAccessibilityService.dump()` (`adb shell dumpsys`, restricted to `SHELL_UID`/`ROOT_UID` via `android.permission.DUMP`) before building UI, measuring `getSurroundingText`, selection-confirmed `setSelection` + `commitText` on composing and finished words, emoji surrogate pairs, `@mentions`, `onStartInput` filtering, and Android 14+ `accessibilityDataSensitive="yes"` with Gboard across target apps.

### 4. Non-Overridable Input Policy Engine (`:policy-engine`)

`SystemContextInspector` decodes `EditorInfo.inputType` and `EditorInfo.imeOptions` using `android.text.InputType` and `android.view.inputmethod.EditorInfo` constants into pure semantic `InputContext` fields (`packageName`, `editorInfoValid`, `fieldKind`, `noPersonalizedLearning`, `isEditable = editorInfo.inputType != InputType.TYPE_NULL`). Focused-node sensitivity (`isPassword()`, password variations in `getInputType()`, and `isAccessibilityDataSensitive()` on API 34+) is passed as a trailing lazy predicate `isNodeSensitive: () -> Boolean` invoked only at Rule 10 after Rules 1–9 succeed, guaranteeing zero cross-process `findFocus(FOCUS_INPUT)` IPC on excluded or banking apps. Manifest sets `android:isAccessibilityTool="false"`, `android:canRetrieveWindowContent="true"`, and `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`.

`InputPolicyEngine.evaluate(context, config, isNodeSensitive)` enforces a strict 1-to-10 non-overridable order returning `GateVerdict`:

1.  `!config.backendReady` (`BackendProfile.Unconfigured`, missing credentials on auth-requiring profile, or `CredentialState.CORRUPTED_REQUIRES_REENTRY`) -> `DENIED_UNCONFIGURED`.
2.  `config.crashCircuitOpen` (startup `ActivityManager.getHistoricalProcessExitReasons()` finding `>= 3` `REASON_CRASH`/`REASON_CRASH_NATIVE`/`REASON_ANR` exits with `timestamp > crashCircuitAcknowledgedAt`, sorted ascending before testing sliding window `t[i + 2] - t[i] <= 60_000L`, latched until manual acknowledgement) -> `DENIED_CRASH_CIRCUIT_OPEN`.
3.  `config.globallyPaused` -> `DENIED_PAUSED`.
4.  `context.packageName in config.securityPackages` (own package, every `android.view.InputMethod`, and every `android.service.autofill.AutofillService` or API 34+ `android.service.credentials.CredentialProviderService` that is not an ordinary web browser, via `PackageManager` queries) -> `DENIED_SECURITY_PACKAGE`. Many browsers (Brave, Firefox, Edge, Opera) also fill in passwords for other apps, so a password filler counts as a browser if it has an exported activity for any `http` address (`ACTION_VIEW` + `CATEGORY_BROWSABLE` without a host, `MATCH_ALL`) and no accessibility service of its own, which password managers with a built-in browser have. In such a browser only text on web pages (`TYPE_TEXT_VARIATION_WEB_EDIT_TEXT`) passes this rule, because its own screens take secrets such as sync code words in ordinary text fields. Rules 5–10 still apply.
5.  `context.packageName.isNullOrBlank() || context.packageName !in config.allowlistedPackages` (new installs default to disabled; launcher apps listed via `ACTION_MAIN` + `CATEGORY_LAUNCHER` without `QUERY_ALL_PACKAGES`) -> `DENIED_NOT_ALLOWLISTED`.
6.  `!context.editorInfoValid` -> `DENIED_SENSITIVE_INPUT_TYPE` (fail closed).
7.  `!context.isEditable` -> `DENIED_NOT_EDITABLE`.
8.  `context.fieldKind != FieldKind.PROSE` (`PASSWORD`, `NUMBER`, `PHONE`, `DATETIME`, `URI`, `EMAIL`, and fail-closed `UNKNOWN`) -> `DENIED_SENSITIVE_INPUT_TYPE`.
9.  `context.noPersonalizedLearning` (`IME_FLAG_NO_PERSONALIZED_LEARNING` — incognito browser tabs and Signal Incognito Keyboard) -> `DENIED_INCOGNITO_IME_FLAG`.
10. `isNodeSensitive()` (evaluated lazily via `findFocus(FOCUS_INPUT)`; Android 14+ hides `accessibilityDataSensitive="yes"` views from the service instead of flagging them, so a focused node that is still not found after a brief retry counts as sensitive) -> `DENIED_NODE_SENSITIVE`; otherwise `ALLOWED`.

### 5. Unified LanguageTool Transport, Markup Masking & Pacing (`:lt-transport` & `:session-core`)

*   **Two User-Supplied Backend Profiles & URL Normalization:** `LanguageToolClient` implements `:session-core`'s `LanguageToolGateway`, fetching active configuration via `BackendConfigPort` and normalizing `baseUrl` by validating `http`/`https` with a non-empty host and stripping trailing `/`, `/v2/check`, and `/v2` before appending `/v2/check`:
    *   `BackendProfile.PremiumCloud`: `data object` fixed to `https://api.languagetoolplus.com`; both `username` and `apiKey` are fetched exclusively from encrypted `CredentialStore` (`BackendCredentials.PremiumKey`).
    *   `BackendProfile.SelfHosted(baseUrl, authType)`: User-entered base URL (preserving subpaths such as `https://host/lt`), optional encrypted Basic Auth, Bearer token, or custom header. Zero fallback between profiles when unreachable.
*   **HTTPS & CA Store Enforcement:**
    *   `res/xml/network_security_config.xml` restricts `api.languagetoolplus.com` (`includeSubdomains="true"`) to `cleartextTrafficPermitted="false"` with `<certificates src="system" />` only, while `<base-config cleartextTrafficPermitted="true">` trusts `<certificates src="system" />` and `<certificates src="user" />` outside that domain.
    *   One singleton `OkHttpClient` (`cache(null)`, `followRedirects(false)`, `followSslRedirects(false)`, zero body logging) derives profile-specific timeout clients via `.newBuilder()` (`2 s` connect / `8 s` read / `10 s` call for self-hosted; `5 s` / `10 s` / `15 s` for Premium).
    *   `TransportCircuitBreaker` (bypassed for `PremiumCloud`) trips after 3 consecutive self-hosted `IOException` or `502`/`503`/`504` responses with bounded exponential cooldown (`30 s -> 60 s -> 2 min -> 5 min -> 15 min`), single-probe half-open testing, and immediate `reset()` on `ConnectivityManager.NetworkCallback` transitions or manual pill retry.
    *   Configuring an `http://` self-hosted URL displays an in-app warning that network security is user-managed and recommends HTTPS, Tailscale, or WireGuard.
*   **LanguageTool `/v2/check` Protocol, `MarkupMasker` & Single-Request `testConnection()`:**
    *   `MarkupMasker` tokenizes spans in strict precedence (fenced code blocks > inline backtick code > Markdown links `[label](url)` keeping `label` as `text` > URLs > `@mentions`/`#channels` > `\uFFFC`) into `AnnotationSegment`s whose concatenated `text` + `markup` strings equal `trimmedText` verbatim, with `interpretAs = " "` for fenced blocks/`\uFFFC` and `"Alice"`/`"word"` placeholders for mentions/inline code/URLs. LanguageTool's `AnnotatedText` maps returned `offset`/`length` natively into raw UTF-16 coordinates; `CheckPipeline` validates returned `offset`/`length` bounds and surrogate boundaries and drops any malformed match or match overlapping a `markup` span or `\uFFFC`.
    *   `LanguageToolClient` obeys strict LanguageTool `/v2/check` constraints: send `data` iff `MarkupMasker` produced at least one `Markup` segment and `text` otherwise (never both—sending both returns HTTP 400), send `preferredVariants` only when `language == "auto"` (sending with a fixed language returns HTTP 400), and pass active `disabledRules` (also filtered locally in `MatchPostProcessor`).
    *   Unknown-key-tolerant DTOs use `Json { ignoreUnknownKeys = true; isLenient = false; explicitNulls = false }` with nullable optional metadata fields (`detectedLanguage.confidence`, `rule.issueType`, `rule.subId`), mapping non-JSON reverse-proxy HTML bodies (`401/403`, `413`, `429`, `502/503`) to `GatewayError`.
    *   `testConnection()` executes a **single** synthetic `POST /v2/check` (`language = "en-US"`, `text = "This is a tset."`, including configured auth) and maps standard OkHttp exceptions and HTTP statuses (`UnknownHostException` -> DNS, `SocketTimeoutException`/`ConnectException` -> Timeout/VPN, `SSLHandshakeException` -> TLS/CA, `3xx` -> RedirectBlocked, `401/403` -> AuthFailed, `200` -> OK + `software.version` + total RTT ms) with zero custom `EventListener` overhead.
*   **Pacing, Multilingual Resolution & Personal Dictionary:**
    *   Skip network calls whenever `(SHA-256(trimmedWindow), resolvedLanguage, ruleConfigHash)` equals the active in-RAM snapshot, cancel in-flight calls on renewed typing, and handle `HTTP 429` / `Retry-After` cooldowns reactively (parsing delta-seconds or HTTP-date clamped to `[1 s, 300 s]`, defaulting to `60 s` when omitted, and cancelling on renewed edits). Support optional `CheckMode.MANUAL` (shows `ManualPrompt` until pill tap or 60 s idle TTL).
    *   `LanguageResolver` evaluates `Session Quick-Switch` > `Per-App Default` > `Global Configured Mode` (`language = "auto"`, `preferredVariants = listOf("en-US")`, optional `motherTongue`, default `minAutoCheckChars = 5`).
    *   `MatchPostProcessor` filters spelling matches (`issueType == "misspelling"` or `categoryId == "TYPOS"`) locally in memory against `WordNormalizer` (Unicode NFC + curly/typographic apostrophe folding `\u2018`, `\u2019`, `\u02BC`, `\uFF07` -> `'` + `Locale.ROOT` case rules), matching `languageTag == null` (global) or active/detected language; filters `disabledRules` (`scopePackage == null` or active `packageName`); and filters volatile `"Ignore once"` items keyed by `(ruleId, matchedText)`. Per-app `casualChatPreset` passes `disabledCategories=CASING`.

### 6. Local Persistence & Encryption (`:storage-local`)

Checked text and check responses never enter `:storage-local`. Persistent stores are singletons in `AppContainer` executing I/O on `Dispatchers.IO`:

1.  **Versioned Settings DataStore (`settings_v1.json`):** Typed `androidx.datastore:datastore` (`context.dataStoreFile("settings_v1.json")`) using `kotlinx.serialization` (`schemaVersion = 1`, `activeBackendProfile` metadata with zero credentials, `globallyPaused: Boolean = false`, `crashCircuitAcknowledgedAt: Long = 0L`, `languageConfig`, `checkMode`, `delimiterDebounceMs = 600L`, `composingDebounceMs = 1200L`, `minAutoCheckChars = 5`, `pillAnchorByOrientation`).
2.  **Encrypted `CredentialStore` (`credentials_v1.enc`):** Typed DataStore (`context.dataStoreFile("credentials_v1.enc")`) encrypting `StoredCredentialsEnvelope(boundProfileKey, credentials)` with Google Tink AEAD (`AeadConfig.register()`, `KeyTemplates.get("AES256_GCM")`, `prefFileName = "ltandroid_tink_keyset_prefs"`, `keysetName = "ltandroid_cred_keyset"`, `masterKeyUri = "android-keystore://ltandroid_cred_master_key"`, `keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)`, and fixed domain-separation AAD `"ltandroid.credentials.v1:credentials_v1.enc".encodeToByteArray()`). `data_extraction_rules.xml` excludes both `datastore/credentials_v1.enc` and `ltandroid_tink_keyset_prefs.xml` from `<cloud-backup>` and `<device-transfer>`. Two-layer recovery guards both `AndroidKeysetManager` initialization (via a synchronized `@Volatile` `Aead` holder) and `Serializer.readFrom()` (wrapping `GeneralSecurityException`, `IOException` including Tink's shaded `InvalidProtocolBufferException`, and `SerializationException` into `CorruptionException` for `ReplaceFileCorruptionHandler`), atomically clearing ciphertext, keyset prefs, and the Keystore master key alias, regenerating the keyset, and emitting `CredentialState.CORRUPTED_REQUIRES_REENTRY` (blocking checks as `DENIED_UNCONFIGURED`). `BackendConfigPort` updates profile and credentials atomically and rejects credentials whose `boundProfileKey` does not match `activeProfile.profileKey()`.
3.  **Raw `SQLiteOpenHelper` (`lt_local.db`, WAL via `setWriteAheadLoggingEnabled(true)` in `init`, schema v1):** Parameterized queries only, numbered `MIGRATIONS` registry, and in-memory `MutableStateFlow` backing caches in `LocalRepositories` refreshed after every write/import so `LTAndroidAccessibilityService` and Compose UI react immediately:

```sql
CREATE TABLE personal_dictionary (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    word TEXT NOT NULL,
    normalized_key TEXT NOT NULL,
    language_tag TEXT,
    case_sensitive INTEGER NOT NULL DEFAULT 0,
    created_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX idx_dict_lookup
    ON personal_dictionary(normalized_key, case_sensitive, COALESCE(language_tag, ''));

CREATE TABLE app_policies (
    package_name TEXT PRIMARY KEY,
    enabled INTEGER NOT NULL DEFAULT 0,
    force_read_only INTEGER NOT NULL DEFAULT 0,
    default_language TEXT,
    casual_chat_preset INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

CREATE TABLE disabled_rules (
    rule_id TEXT NOT NULL,
    scope_package TEXT,
    created_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX idx_disabled_rules_unique
    ON disabled_rules(rule_id, COALESCE(scope_package, ''));
```

**Backup Export/Import (`SettingsBackupCodec`):** Exports DataStore settings and all three SQLite tables into versioned JSON (`SettingsBackupEnvelope`, unconditionally excluding credentials). Import validates `backupSchemaVersion`, captures the current DataStore snapshot in memory, writes the new DataStore settings (forcing `globallyPaused = false`), clears `CredentialStore` whenever `importedProfile.profileKey() != previousProfile.profileKey()` (preserving credentials on same-device dictionary restores while requiring re-entry on fresh installs or endpoint changes), and executes a `BEGIN IMMEDIATE ... COMMIT` replace-all SQLite transaction (rolling DataStore back to the prior snapshot if SQLite throws).

### 7. Non-Focusable Material Design 3 Overlay & Companion UI (`:app`)

*   **Overlay Window Contract:** `OverlayHost` obtains `WindowManager` strictly from the `AccessibilityService` context and attaches a `TYPE_ACCESSIBILITY_OVERLAY` window (without `SYSTEM_ALERT_WINDOW` permission) using immutable flags `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_WATCH_OUTSIDE_TOUCH | FLAG_SECURE`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `Gravity.TOP or Gravity.START`, `PixelFormat.TRANSLUCENT`, and `WRAP_CONTENT` bounds (zero full-screen scrim). A lightweight `FrameLayout` wrapper intercepts `MotionEvent.ACTION_OUTSIDE` in `dispatchTouchEvent`/`onTouchEvent` to collapse expanded cards.
*   **Compose Lifecycle & Sub-Window Prohibition:** `OverlayLifecycleOwner` calls `savedStateRegistryController.performAttach()` and `performRestore(null)` before `ON_CREATE`/`ON_START`/`ON_RESUME` and binds to `ComposeView` with `ViewCompositionStrategy.DisposeOnDetachedFromWindow` (zero manual `Recomposer`, zero `rememberSaveable` on text/matches). `OverlayHost` reuses one live `OverlayViewHolder` across visible state transitions (`Checking -> Ready -> AllClear`) via `StateFlow` and `updateViewLayout` for flicker-free rendering; on `Visible -> Hidden`/`IDLE`, it moves lifecycle to `ON_DESTROY`, calls `WindowManager.removeViewImmediate()`, and nulls the holder, allocating a fresh `OverlayViewHolder` on the next `Hidden -> Visible` transition. Material Design 3 sub-window popups (`DropdownMenu`, `ModalBottomSheet`, `TooltipBox`) are prohibited inside `TYPE_ACCESSIBILITY_OVERLAY`; inline chips handle language switching (`"Auto"` + up to 4 configured/per-app languages).
*   **Empty-Field, Zero-Match, Touch Ergonomics & Drag/Swipe UX:** The pill stays hidden on empty fields, below `minAutoCheckChars`, and when an automatic check returns 0 matches (with no active `UndoSnapshot`). Interactive controls enforce `48.dp` minimum touch targets (`minimumInteractiveComponentSize()`) with TalkBack `contentDescription` and polite live-region semantics so taps do not miss into the underlying app. After an explicit manual check with 0 matches or after applying the final card fix, the pill shows a 1.5-second `AllClear` checkmark badge (staying open while `Undo` is active) before auto-hiding. Vertical drag (`> 12.dp`) persists normalized edge coordinates; horizontal swipe (`> 48.dp`) transitions to `Excluded`, cancelling in-flight calls and releasing buffers until next `onStartInput`. IME bounds read synchronously via `getWindows()` on `onStartInput` and update via session-scoped `TYPE_WINDOWS_CHANGED`, clamped against `WindowManager.currentWindowMetrics` and `WindowInsets` (`statusBars`, `displayCutout`, `navigationBars`).
*   **Companion Surfaces:**
    *   `ProcessTextActivity`: Translucent Material Design 3 bottom-sheet Activity (`FLAG_SECURE`, `excludeFromRecents="true"`) invoking stateless `CheckPipeline` and `CorrectionCardContent` with local draft editing, `"No issues found"` zero-match handling, and `"Replace"` / read-only copy confirmation.
    *   `PauseQuickSettingsTileService`: Active Quick Settings tile (`META_DATA_ACTIVE_TILE = true`) where single-tap toggles `globallyPaused` (`Tile.STATE_ACTIVE` / `"Active"`, `Tile.STATE_INACTIVE` / `"Paused"`, or `Tile.STATE_UNAVAILABLE` with `"Setup required"`, `"Service off"`, or `"Crash guard"`, synced via `TileService.requestListeningState()`). Long-pressing the tile invokes `ACTION_QS_TILE_PREFERENCES` routed directly to `MainActivity` (`Onboarding` when `Unconfigured`, otherwise `Diagnostics` with the live pause reason and a 1-tap **"Open System Accessibility Settings"** button).
    *   `MainActivity`: Presents full-screen first-run `OnboardingScreen` (hiding the bottom bar until configured, with a `"Skip to Settings / Import Backup"` secondary action) outside a 5-tab Material Design 3 `NavigationBar` (`Backend`, `Apps`, `Checking`, `Dictionary`, `Diagnostics`). Uses `singleTop` launch mode (`onCreate` + `onNewIntent`) for Quick Settings routing, applies `FLAG_SECURE` dynamically on `Onboarding`/`Backend` credential routes, and provides the Android 13 vs. 14/15 Enhanced Confirmation Mode two-pass Restricted Settings wizard, `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` check, SAF backup export/import (`CreateDocument`/`OpenDocument`), and redacted diagnostic sharing (`Intent.ACTION_SEND` `text/plain`).

### 8. Structured PII-Free Local Diagnostics & `dumpsys` Contract

All runtime logs and diagnostic outputs enforce a metadata-only allowlist prohibiting raw text, LanguageTool `context`/`sentence`/`replacements`, `username`, `apiKey`, and auth headers.

*   **Volatile RAM Trace Ring Buffer:** Stores the last 100 `TraceEvent` items (`timestampMs`, `sessionId`, `checkId`, `documentRevision`, `fromState`, `toState`, `reasonCode`, `packageOrSentinel`, `utf16Length`, `httpStatus`, `editOutcome`). Every denied gate verdict redacts `packageName` to a category sentinel (`<non-allowlisted>`, `<security-pkg>`, `<incognito>`, `<sensitive-field>`, or `<denied-state>`).
*   **`dumpsys` Inspection Contract:** `LTAndroidAccessibilityService.dump(fd, writer, args)` verifies `android.permission.DUMP` / shell-or-root caller UID and outputs single-line PII-free JSON via `ServiceDiagnosticsDumper` framed between `LTANDROID_DIAG_JSON_BEGIN` and `LTANDROID_DIAG_JSON_END` delimiter lines (`serviceBound: Boolean`, `imeFlagActive: Boolean`, `dormantProfile: Boolean`, `backendType: String`, `sessionId: String?`, `fsmState: String`, `lastGateVerdict: String`, `lastEditOutcome: String?`, `pillRect: RectDto?`, `cardRect: RectDto?`, `volatileTextBuffersEmpty: Boolean`, `lastProcessExitReason: String?`, `recentTraces: List<TraceEventDto>`).
*   **Connection Probe & Redacted Export:** Settings exposes single-request "Test Connection" (`POST /v2/check` -> typed status + `software.version` + RTT ms) and user-previewed redacted diagnostic export including app version, API level, OEM, WebView version, and active IME package.

## Alternatives Considered

### Alternative A: Android `SpellCheckerService`

*   **Pros:** Native Android spellcheck API requiring no `AccessibilityService`, no overlay window management, and no Restricted Settings unlock flow.
*   **Cons:** Primarily targets standard `TextView`/`EditText` integrations, exhibits inconsistent support across non-native toolkits (Compose, React Native, WebView, Flutter) and OEM builds, and lacks multi-word grammar explanation cards or custom LanguageTool rule controls.
*   **Reason for Rejection:** Insufficient cross-toolkit and grammar-card capability compared to `AccessibilityInputConnection` plus `ACTION_PROCESS_TEXT`.

### Alternative B: Android 12 and Older (`API < 33`) via `ACTION_SET_TEXT` / Clipboard Paste Workarounds

*   **Pros:** Expands compatibility to Android 10–12 devices without requiring `FLAG_INPUT_METHOD_EDITOR`.
*   **Cons:** `ACTION_SET_TEXT` overwrites full node buffers as plain text (stripping formatting, mentions, cursor state, and undo stacks), `ACTION_PASTE` overwrites the user's clipboard and triggers Android 13+ paste toasts, and both fail inconsistently in WebViews and Flutter.
*   **Reason for Rejection:** Requiring `minSdk = 33` avoids maintaining a destructive second mutation engine.

### Alternative C: Per-Character Inline Squiggly Underlines

*   **Pros:** Visually familiar desktop/browser cue positioned directly beneath flagged words.
*   **Cons:** Depends on `EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY` (frequently omitted in WebViews and Flutter), lags behind scrolling render frames at 60–120 Hz, and collides visually with keyboard spellcheck lines.
*   **Reason for Rejection:** A floating pill and expandable correction card works consistently across toolkits without per-character screen coordinates.

### Alternative D: Per-App Allowlist With a "Select All" Button (Opt-Out Blocklist Mimicry)

*   **Pros:** Fewer initial taps for users wanting coverage across many apps at once.
*   **Cons:** Android's `ApplicationInfo.category` defines no banking, finance, or security category, making automatic exclusion of regional banks, wallets, and standalone authenticators impossible and creating ambiguous defaults for newly installed apps.
*   **Reason for Rejection:** A strict opt-in allowlist eliminates silent sensitive-app exposure and keeps newly installed apps disabled by default.

### Alternative E: Built-In Free Public LanguageTool Cloud Tier (`api.languagetool.org`)

*   **Pros:** Zero-cost trial path for users without a Premium key or self-hosted server.
*   **Cons:** IP-scoped 20 requests/minute and 75,000 characters/minute caps collide across mobile carrier CGNAT and shared Wi-Fi, conflict with LanguageTool's public API automated-traffic terms, and require aggressive client-side throttling.
*   **Reason for Rejection:** Scoping exclusively to user-supplied Premium API keys and self-hosted servers eliminates CGNAT `429` failures and public-API ToS conflicts.

### Alternative F: Custom In-App CA/TLS Importer & Programmatic LAN/VPN Roaming Guards

*   **Pros:** Allows per-app PEM CA trust without Android user-CA installation and programmatically blocks off-VPN cleartext LAN traffic.
*   **Cons:** Adds custom `X509TrustManager` crypto code, certificate-rotation UI, and VPN-state policy plumbing for self-hosted setups.
*   **Reason for Rejection:** Android's native `<certificates src="user" />` outside `api.languagetoolplus.com`, `followRedirects(false)`, and in-app HTTPS/Tailscale/WireGuard guidance keep self-hosted transport simple while keeping network security user-managed.

### Alternative G: Contributing LanguageTool Integration to an Open-Source Keyboard (HeliBoard, FlorisBoard, FUTO Keyboard)

*   **Pros:** Synchronous `InputConnection` ownership avoids accessibility IPC races, Gboard composing conflicts, Restricted Settings friction, and banking anti-fraud lockouts.
*   **Cons:** Forces users to replace proprietary keyboards such as Gboard or SwiftKey.
*   **Reason for Rejection:** Preserving the user's preferred keyboard is a primary scope boundary; keyboard integration remains separate potential upstream work.

### Alternative H: `TYPE_APPLICATION_OVERLAY` and `EncryptedSharedPreferences` (`security-crypto`)

*   **Pros:** Common patterns in older Android documentation.
*   **Cons:** `TYPE_APPLICATION_OVERLAY` adds a second sensitive permission (`SYSTEM_ALERT_WINDOW`); `androidx.security:security-crypto` is deprecated and suffers OEM Android Keystore backup/restore decryption failures.
*   **Reason for Rejection:** `TYPE_ACCESSIBILITY_OVERLAY` removes the `SYSTEM_ALERT_WINDOW` permission requirement, and Jetpack DataStore + Google Tink AEAD replaces deprecated `security-crypto`.

### Alternative I: Single Gradle Module (`:app`) or Compile-Time DI (Hilt/KSP)

*   **Pros:** Single-module minimizes initial Gradle build files; Hilt/KSP automates constructor wiring across Android entry points.
*   **Cons:** Single-module relies on convention rather than compiler enforcement to isolate pure-JVM core logic; Hilt/KSP adds annotation-processing build overhead and Kotlin/AGP/KSP version lockstep for four Android entry points.
*   **Reason for Rejection:** Multi-module Gradle with manual `AppContainer` constructor injection enforces pure-JVM boundaries at compile time without KSP overhead.

### Alternative J: DataStore-Only JSON or Room SQLite (KSP) for Tabular Storage

*   **Pros:** DataStore-only avoids SQLite and reuses JSON directly; Room provides compile-time SQL verification and `MigrationTestHelper`.
*   **Cons:** DataStore-only rewrites the entire file on single dictionary/policy changes with no SQL indexing; Room re-introduces KSP into the Gradle build.
*   **Reason for Rejection:** Combining DataStore (settings and Tink credentials) with raw `SQLiteOpenHelper` (personal dictionary, app policies, disabled rules) preserves indexed row-level storage without KSP, mitigated by automated migration and round-trip tests.

### Alternative K: Declarative Nix Android SDK + Emulator in `devenv.nix`

*   **Pros:** Single-command hermetic SDK and emulator provisioning from `/nix/store`.
*   **Cons:** Read-only `/nix/store` SDK trees break Gradle auto-downloads of SDK patches, pull multi-GB Nix derivations, and lag behind Android Gradle Plugin updates.
*   **Reason for Rejection:** Hybrid `devenv.nix` (Nix JDK 17 + `aapt2`/`sdkmanager` + `android-fhs` wrapper paired with writable `ANDROID_HOME` outside synced directories) avoids read-only store conflicts while preserving NixOS compatibility.

### Alternative L: Native Android Views (XML/MDC) Instead of Jetpack Compose in `OverlayHost`

*   **Pros:** Lower memory overhead inside a bound `AccessibilityService` and no Compose lifecycle/popup-token pitfalls inside `TYPE_ACCESSIBILITY_OVERLAY`.
*   **Cons:** Requires duplicating the Material Design 3 correction card UI across XML Views (overlay) and Jetpack Compose (`ProcessTextActivity` and Settings).
*   **Reason for Rejection:** Jetpack Compose with `ViewCompositionStrategy.DisposeOnDetachedFromWindow` and prohibited sub-window popups shares one `CorrectionCardContent` across both surfaces without maintaining duplicate UI stacks.

### Alternative M: Fully On-Device LanguageTool / Grammar Engine

*   **Pros:** Works completely offline with zero network transmission and zero external server setup.
*   **Cons:** Full LanguageTool multilingual rulesets and n-gram data require hundreds of megabytes of storage and JVM heap memory incompatible with an always-bound mobile `AccessibilityService`.
*   **Reason for Rejection:** Offloading proofreading to a user-owned LanguageTool Premium or self-hosted server keeps APK size, RAM usage, and battery footprint practical on Android devices.

## Risks & Mitigations

*   **Non-atomic `AccessibilityInputConnection` write race & active Gboard composition:** `AccessibilityInputConnection` lacks `beginBatchEdit()`/`replaceText()`, so every edit requires `setSelection` + `commitText`. *Mitigation:* Confirm by read-back that the selection settled on exactly the original text before `commitText`, degrade partial composing overlaps to Tier B copy (`COMPOSING_LOCKED`), and offer 1-tap copy of the pre-edit snapshot if `PARTIAL_OR_OFFSET_MISMATCH` occurs.
*   **Banking anti-fraud lockouts & privileged accessibility flags:** Declaring `canRetrieveWindowContent="true"` and `FLAG_RETRIEVE_INTERACTIVE_WINDOWS` can trigger banking anti-fraud SDKs (Promon Shield, GuardSquare, AppDome) even when banking apps are excluded. *Mitigation:* Keep `android:isAccessibilityTool="false"`, switch to Dormant Profile when paused, route Quick Settings tile long-press to Service Controls with a 1-tap System Accessibility Settings shortcut, and retain `ACTION_PROCESS_TEXT` (Tier C) when the service is disabled.
*   **OEM background kills & Android 13–15 Restricted Settings friction:** OEM battery managers kill idle `AccessibilityService` processes silently, and sideloaded APKs require a two-pass Restricted Settings unlock. *Mitigation:* Guide Android 13 vs. 14/15 Enhanced Confirmation Mode setup in `OnboardingScreen`, check `PowerManager.isIgnoringBatteryOptimizations`, and surface `ActivityManager.getHistoricalProcessExitReasons()` in Diagnostics.
*   **Signal Incognito Keyboard interaction:** Signal's Incognito Keyboard sets `IME_FLAG_NO_PERSONALIZED_LEARNING`, causing `InputPolicyEngine` to pause IME-session checking inside Signal (`DENIED_INCOGNITO_IME_FLAG`). *Mitigation:* Surface an explicit diagnostic explanation; users keeping Signal's Incognito Keyboard enabled use Tier C (`ACTION_PROCESS_TEXT`) rather than weakening the incognito exclusion gate.
*   **User-managed cleartext `http://` roaming exposure:** A home LAN `http://192.168.x.x` configuration can transmit drafts and Basic/Bearer auth headers on untrusted Wi-Fi networks sharing the same RFC1918 subnet. *Mitigation:* Restrict `api.languagetoolplus.com` to HTTPS + system CAs, disable HTTP redirects (`followRedirects(false)`), display explicit in-app warnings recommending HTTPS, Tailscale, or WireGuard when saving `http://`, and document this residual risk for self-hosted users.
*   **ART/JVM `String` retention in heap:** Garbage-collected immutable `String` instances cannot be cryptographically zeroed on field exit. *Mitigation:* Drop all strong references immediately on exit triggers, enforce `OkHttpClient.cache(null)`, ban `rememberSaveable` on text/matches, and document the GC boundary transparently.
*   **Cursor-window truncation & shared multi-device quotas:** Automatic checks cover `<= 4,000` UTF-16 code units around the cursor, and LanguageTool Premium quotas are shared across desktop/mobile devices on the same account. *Mitigation:* Trim windows inward to paragraph/sentence boundaries, skip unchanged `(windowHash, language, rules)` snapshots, and respond reactively to `HTTP 429` / `Retry-After` cooldowns.
*   **Raw `SQLiteOpenHelper` schema evolution:** Hand-written SQL strings lack compile-time verification. *Mitigation:* Parameterized queries only, numbered `onUpgrade` migration functions, WAL mode via `setWriteAheadLoggingEnabled(true)` on `Dispatchers.IO`, and mandatory instrumented migration/round-trip tests.

## Non-Functional Requirements

### Security & Privacy

*   **Zero remote telemetry & zero draft persistence:** Outbound traffic goes solely to the configured LanguageTool endpoint (`/v2/check`). `OkHttpClient` enforces `cache(null)`, logs enforce the metadata-only allowlist (redacting denied `packageName`s to category sentinels), and strong references to drafts/matches/Undo drop on `onFinishInput`, field switch, `ACTION_SCREEN_OFF`, `onUnbind`/`onDestroy`, swipe-dismiss, and 60-second idle TTL.
*   **Backup, screen-capture & credential hardening:** `android:allowBackup="false"`, `data_extraction_rules.xml` excludes `datastore/credentials_v1.enc` and `ltandroid_tink_keyset_prefs.xml` from both `<cloud-backup>` and `<device-transfer>`, and `FLAG_SECURE` protects `TYPE_ACCESSIBILITY_OVERLAY`, `ProcessTextActivity` (`excludeFromRecents="true"`), and credential routes in `MainActivity`.
*   **HTTPS & CA Store Enforcement:** `network_security_config.xml` restricts `api.languagetoolplus.com` (`includeSubdomains="true"`) to HTTPS + system CAs only; `OkHttpClient` enforces `followRedirects(false)` and `followSslRedirects(false)`.
*   **Platform privacy alignment:** `android:isAccessibilityTool="false"` preserves Android 14+ `accessibilityDataSensitive="yes"` view restrictions.

### Performance & Latency

*   **Minimal Idle Overhead:** Dormant Profile unbinds the IME hook (`eventTypes = 0`) when paused, unconfigured, or with an empty allowlist; Active Profile avoids `TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_VIEW_TEXT_CHANGED`, and `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`, enables `TYPE_WINDOWS_CHANGED` only during active sessions, and runs O(1) package filtering on `onStartInput`.
*   **Bounded IPC & Network Budgets:** Automatic reads cap at 4,000 UTF-16 code units via single-flight `Dispatchers.IO` (`withTimeoutOrNull(200)`); self-hosted timeouts cap at `2 s` connect / `8 s` read / `10 s` call (Premium: `5 s` / `10 s` / `15 s`) with exponential circuit-breaker backoff (`30 s` to `15 min`).
*   **Target Pre/Post-Write Budgets (unmeasured targets to validate in initial spike):** Target pre-write anchor read `<= 30 ms`; selection confirmation `<= 150 ms`; post-write read-back settling interval `50 ms` (capped at `250 ms`). A busy editor may take longer before it is given up: up to `1 s` before the write, and up to `1 s` (old text) or `5 s` (no answer) after it.

### Rollout, Compatibility & Rollback

*   **Sideload Upgrade Continuity:** Freezing `applicationId` (`io.github.clementpoiret.ltandroid`) and `LTAndroidAccessibilityService` FQCN preserves `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` across same-key in-place upgrades. Side-by-side testing uses `.debug` and `.beta` `applicationIdSuffix`.
*   **Rollback & Reinstall Portability:** `SettingsBackupEnvelope` exports and imports DataStore settings and SQLite tables (unconditionally excluding credentials) with snapshot rollback on import error.
*   **Failure Circuit Breakers:** OS-backed sliding-window crash detection (`ActivityManager.getHistoricalProcessExitReasons()`, filtered timestamps sorted ascending with `>= 3` crashes/ANRs within 60 s after `crashCircuitAcknowledgedAt`) latches paused until manual acknowledgement; Tink corruption resets ciphertext, keyset prefs, and the Keystore master key alias atomically; per-app `forceReadOnly` toggles allow immediate downgrade of misbehaving apps.

## Open Questions

*   **Question 1 — Empirical Gboard Spike App Availability & Go/No-Go Threshold:** Which specific apps from the target list (Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome, Obsidian) are installed and logged in on the physical ADB test device for the initial `AccessibilityInputConnection` feasibility spike? **Go/No-Go Criterion:** Retain Tier A (verified in-place replacement) as the primary IME-session flow if native `EditText`, Compose, and React Native inputs pass verified writes with Gboard active; if major messaging apps fail verified writes, pivot the primary UX to Tier B (read-only card + 1-tap copy) plus Tier C (`ACTION_PROCESS_TEXT`).

## Future Improvements

*   **On-Device Constrained Language Pre-Classifier:** Bundle compact open-source n-gram profiles constrained to the user's 2–4 active languages to raise short-message bilingual accuracy without server round-trips.
*   **Expanded `MarkupMasker` Syntax Profiles:** Support specialized formats (LaTeX, Org-mode, Jira/Slack syntax) based on user feedback.
*   **Standalone Open-Source Keyboard Integration:** Reuse pure-JVM `:lt-transport` and `:session-core` modules in a separate contribution to an open-source Android IME (HeliBoard, FlorisBoard, or FUTO Keyboard) if keyboard-native integration is pursued later.

--------------------------------------------------------------------------------

## Detailed Implementation Plan

### Execution Sequence & User-Assisted Verification Checkpoints

Implementation follows a single linear dependency order so each layer compiles and passes its JVM or static checks before the next layer builds on it, with Android instrumented tests running on the emulator in Step 6:

1.  **Workspace & Build Scaffold:** Update `devenv.nix`, `devenv.yaml`, and `.gitignore`; create `.editorconfig`, root Gradle build/wrapper/version catalog, minimal buildable module stubs for all 7 modules, SDK/test scripts, `README.md`, and `docs/testing/emulator_and_adb_setup.md`. Verify via `./gradlew help`.
    *   *User Checkpoint A (Local Emulator Setup):* Follow `docs/testing/emulator_and_adb_setup.md` and run `scripts/bootstrap-android-sdk.sh` once to accept Android SDK licenses, install API 35 platform, build-tools `35.0.0`, `platform-tools`, `emulator`, and the `x86_64` system image, and create the `ltandroid-api35` AVD.
2.  **Pure-JVM Core Modules (`:policy-engine`, `:session-core`, `:lt-transport`):** Implement semantic policy models, `InputPolicyEngine`, domain models and ports, `WordNormalizer`, `WindowTrimmer`, `MarkupMasker`, `MatchVerifier`, `MatchPostProcessor`, `LanguageResolver`, stateless `CheckPipeline`, 6-state `SessionController`, `TransportCircuitBreaker`, and OkHttp `LanguageToolClient`. Verify via `./gradlew :policy-engine:test :session-core:test :lt-transport:test :policy-engine:koverVerify :session-core:koverVerify :lt-transport:koverVerify`.
3.  **Android Persistence & Editor Bridge (`:storage-local`, `:editor-bridge`):** Implement DataStore settings, Tink AEAD `CredentialStore` (two-layer corruption recovery), raw `SQLiteOpenHelper` (`LtLocalDatabase`) with WAL, migrations, reactive `MutableStateFlow` repositories, and `SettingsBackupCodec`, plus `AccessibilityInputBridge` and `SystemContextInspector` with JVM unit tests. Verify via `./gradlew :storage-local:assembleDebug :editor-bridge:testDebugUnitTest` (instrumented `:storage-local` tests run in Step 6).
4.  **Minimal Accessibility Service Shell, Debug Spike Hook & Empirical Gboard Spike (`:app`, `:test-harness`):** Wire `LTAndroidApplication`, `AppContainer`, fixed-FQCN `LTAndroidAccessibilityService`, `ServiceDiagnosticsDumper`, `app/src/debug/kotlin/io/github/clementpoiret/ltandroid/debug/DebugSpikeHook.kt` (no-op stub in `app/src/release/`), a minimal placeholder launcher `MainActivity` (required so freshly sideloaded APKs exit stopped state and expose Restricted Settings), and `:test-harness` (`EditText`, `NoOffsetEditText`, Compose `BasicTextField`, `WebView`), deferring `OverlayHost`, `ProcessTextActivity`, `PauseQuickSettingsTileService`, and full `MainActivity` UI wiring to Step 5. Verify via `./gradlew :app:assembleDebug :test-harness:assembleDebug`.
    *   *User Checkpoint B (Physical-Device Gboard Feasibility Spike):* Connect a physical Android 13+ test device over ADB with Gboard active, install and enable the `debug` build (`io.github.clementpoiret.ltandroid.debug`) via Restricted Settings, and run `scripts/run-adb-smoke.sh` (`configure` / `replace` / `status` / `reset`) across Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome, and Obsidian to evaluate the Go/No-Go criterion, single-IPC active-composing `commitText`, selection-confirmed `setSelection` + `commitText`, `onStartInput` filtering, and Android 14+ `accessibilityDataSensitive="yes"`.
5.  **Material Design 3 Overlay, Companion Surfaces & Onboarding (`:app`):** Build and register `OverlayHost`, `ProcessTextActivity`, `PauseQuickSettingsTileService`, and full `MainActivity` (`Onboarding`, `Backend`, `Apps`, `Checking`, `Dictionary`, `Diagnostics` screens). Verify via `./gradlew :app:assembleDebug :app:testDebugUnitTest ktlintCheck lintDebug`.
6.  **Automated Emulator Suite & Physical-Device ADB Release Smoke Matrix:** Run the full JVM + Kover suite, `ktlintCheck`, `lintDebug`, `scripts/verify-privacy-invariants.sh`, `scripts/run-emulator-tests.sh` (`:storage-local` + `:app` instrumentation tests), `assembleRelease` check, and the Physical-Device ADB Release Smoke Matrix.

### Target Files to Create/Modify

#### Workspace, Build Configuration & Tooling

##### 1. `devenv.nix` and `devenv.yaml` (Modify)
*   **Type / Scope:** Nix development shell configuration.
*   **Proposed Changes:**
    *   `devenv.yaml`: Uncomment `allow_unfree: true`.
    *   `devenv.nix`: Remove placeholder `env.GREET` and `scripts.hello`. Retain `pkgs.git` and add `pkgs.jdk17`, `pkgs.jq`, and `pkgs.gradle` (used once to generate the pinned Gradle `8.11.1` wrapper).
    *   Instantiate an unfree, Android-license-accepted Nixpkgs set (`allowUnfree = true; android_sdk.accept_license = true;`) and bind `androidTools = (androidPkgs.androidenv.composeAndroidPackages { cmdLineToolsVersion = "13.0"; buildToolsVersions = [ "35.0.0" ]; platformVersions = []; includeEmulator = false; includeSystemImages = false; includeNDK = false; }).androidsdk;`. Do not add `androidTools` to `packages` (preventing Nix-store `adb` from colliding on `PATH`); instead expose `scripts.sdkmanager` and `scripts.avdmanager` invoking `${androidTools}/libexec/android-sdk/cmdline-tools/13.0/bin/sdkmanager` and `avdmanager`.
    *   Set static Nix-store `env.JAVA_HOME` and `env.GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${androidTools}/libexec/android-sdk/build-tools/35.0.0/aapt2"`.
    *   Define one `buildFHSEnv` wrapper (`android-fhs` with `glibc`, `zlib`, `ncurses5`, `stdenv.cc.cc.lib`, `libGL`, `libpulseaudio`, `alsa-lib`, `dbus`, `fontconfig`, `freetype`, `nss`, `nspr`, `expat`, `libbsd`, `libxkbcommon`, `libx11`, `libxext`, `libxrender`, `libxtst`, `libxi`, `libxcursor`, `libxdamage`, `libxfixes`, `libxrandr`) and expose `scripts.adb` and `scripts.emulator` invoking `android-fhs -c 'exec "$ANDROID_HOME/platform-tools/adb" "$@"' -- "$@"` and `android-fhs -c 'exec "$ANDROID_HOME/emulator/emulator" "$@"' -- "$@"`.
    *   In `enterShell`, export `$HOME`-relative writable directories (`export ANDROID_HOME="$HOME/.local/share/android-sdk"`, `export ANDROID_AVD_HOME="$HOME/.local/share/android-avd"`, `export GRADLE_USER_HOME="$HOME/.cache/gradle"`) outside synced workspace directories so pure `use devenv` expands `$HOME` cleanly.
    *   Rewrite `enterTest` to verify `java -version` and `git --version` (passes before `./gradlew` is generated in Step 1).
*   **Rationale:** Runs Gradle `aapt2`, `sdkmanager`, `adb`, and the Android emulator on NixOS under pure `devenv` evaluation without duplicate `adb` binaries or synced-directory cache bloat.

##### 2. `.gitignore` and `.editorconfig` (Modify / Create)
*   **Type / Scope:** Version-control ignore rules and Kotlin/Compose ktlint configuration.
*   **Proposed Changes:**
    *   `.gitignore` (Modify): Append `.gradle/`, `.kotlin/`, `**/build/`, `local.properties`, `*.jks`, `*.keystore`, `*.apk`, `*.aab`, `.idea/`, `*.iml`, `.cxx/`, and `captures/`.
    *   `.editorconfig` (Create): Configure `indent_size = 4`, `max_line_length = 120`, and `ktlint_function_naming_ignore_when_annotated_with = Composable`.
*   **Rationale:** Keeps build artifacts, Kotlin caches, and keystores untracked and permits PascalCase Jetpack Compose functions under `ktlintCheck`.

##### 3. `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.properties`, `gradle/wrapper/gradle-wrapper.jar` (Create)
*   **Type / Scope:** Multi-module Gradle root configuration, wrapper (`gradle wrapper --gradle-version 8.11.1`), and pinned version catalog.
*   **Proposed Changes:**
    *   `settings.gradle.kts`: Configure `pluginManagement` repositories (`google()`, `mavenCentral()`, `gradlePluginPortal()`), `dependencyResolutionManagement` (`RepositoriesMode.FAIL_ON_PROJECT_REPOS`, `google()`, `mavenCentral()`), and include `:policy-engine`, `:session-core`, `:lt-transport`, `:storage-local`, `:editor-bridge`, `:app`, and `:test-harness`.
    *   `gradle.properties`: Set `org.gradle.jvmargs=-Xmx2048m`, `org.gradle.caching=true`, `org.gradle.parallel=true`, `android.useAndroidX=true`, and `android.nonTransitiveRClass=true`.
    *   `gradle/libs.versions.toml`: Pin full coordinates and versions:
        *   Plugins: `com.android.application` `8.9.1`, `com.android.library` `8.9.1`, `org.jetbrains.kotlin.jvm` `2.1.21`, `org.jetbrains.kotlin.android` `2.1.21`, `org.jetbrains.kotlin.plugin.compose` `2.1.21`, `org.jetbrains.kotlin.plugin.serialization` `2.1.21`, `org.jlleitschuh.gradle.ktlint` `12.2.0` (engine `1.5.0`), `org.jetbrains.kotlinx.kover` `0.9.1`.
        *   Runtime libraries: `androidx.compose:compose-bom:2025.04.01` (`androidx.compose.ui:ui`, `androidx.compose.material3:material3`, `androidx.compose.material:material-icons-core`, `androidx.compose.ui:ui-tooling-preview`), `androidx.activity:activity-compose:1.10.1`, `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7`, `androidx.savedstate:savedstate-ktx:1.2.1`, `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1`, `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1`, `org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0`, `com.squareup.okhttp3:okhttp:4.12.0`, `androidx.datastore:datastore:1.1.4`, `com.google.crypto.tink:tink-android:1.16.0`.
        *   Test libraries: `org.junit.jupiter:junit-jupiter-api:5.12.1`, `org.junit.jupiter:junit-jupiter-params:5.12.1`, `org.junit.jupiter:junit-jupiter-engine:5.12.1`, `org.junit.platform:junit-platform-launcher:5.12.1` (for pure-JVM modules), `junit:junit:4.13.2` (for Android unit and instrumented tests), `org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1`, `com.squareup.okhttp3:mockwebserver:4.12.0`, `androidx.test:runner:1.6.1`, `androidx.test:core-ktx:1.6.1`, `androidx.test.ext:junit:1.2.1`, `androidx.test.uiautomator:uiautomator:2.3.0`.
    *   `build.gradle.kts`: Configure `ktlint { version.set("1.5.0") }` across all subprojects. On `:policy-engine`, `:session-core`, and `:lt-transport`, configure Kover with `filters { excludes { classes("*$\$serializer") } }` and `verify { rule { minBound(90, CoverageUnit.BRANCH, AggregationType.COVERED_PERCENTAGE) } }`.
*   **Rationale:** Aligns Gradle `8.11.1`, AGP `8.9.1`, and Kotlin `2.1.21` inside their tested compatibility window and enforces branch-coverage verification without KSP.

##### 4. `scripts/bootstrap-android-sdk.sh`, `scripts/run-emulator-tests.sh`, `scripts/run-adb-smoke.sh`, `scripts/verify-privacy-invariants.sh` (Create)
*   **Type / Scope:** Executable bash automation scripts (`#!/usr/bin/env bash`, `set -euo pipefail`).
*   **Proposed Changes:**
    *   `scripts/bootstrap-android-sdk.sh`: Verifies `command -v sdkmanager` and `command -v avdmanager` are on `PATH` (printing setup guidance for `devenv shell` or Android Command-Line Tools if missing), accepts licenses via `{ yes || true; } | sdkmanager --sdk_root="$ANDROID_HOME" --licenses`, installs `platforms;android-35`, `build-tools;35.0.0`, `platform-tools`, `emulator`, and `system-images;android-35;google_apis;x86_64`, and creates the `ltandroid-api35` AVD idempotently only if `avdmanager list avd -c | grep -qx ltandroid-api35` is false (`echo no | avdmanager create avd -n ltandroid-api35 -k "system-images;android-35;google_apis;x86_64" --device pixel_7`).
    *   `scripts/run-emulator-tests.sh`: Boots `ltandroid-api35` headless with `-gpu swiftshader_indirect -no-window -no-audio -no-boot-anim` (or reuses an attached emulator), exports `ANDROID_SERIAL` and targets every command with `adb -s "$ANDROID_SERIAL"`, waits until `sys.boot_completed == 1`, `init.svc.bootanim == stopped`, and `pm path android` succeeds, enables soft keyboard display (`settings put secure show_ime_with_hard_keyboard 1`), installs `:app` and `:test-harness` while running `:storage-local:connectedDebugAndroidTest`, enables `enabled_accessibility_services` and `accessibility_enabled 1` post-install, runs `./gradlew :app:connectedDebugAndroidTest`, and shuts down the emulator if launched by the script.
    *   `scripts/run-adb-smoke.sh`: Provides explicit subcommands (`install`, `configure <allowlist_csv> [base_url]`, `replace <target_text> <replacement_text>`, `reset`, `status`) against an attached physical device (`debug` build `io.github.clementpoiret.ltandroid.debug`). Subcommands `configure`, `replace`, and `reset` invoke `adb shell dumpsys activity service io.github.clementpoiret.ltandroid.debug/io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService` with `spike-configure`, `spike-replace`, or `spike-reset` args during Step 4's Physical-Device Gboard Feasibility Spike; `status` inspects live state in both Step 4 and Step 6's Physical-Device ADB Release Smoke Matrix. Every `dumpsys` call extracts the block between `LTANDROID_DIAG_JSON_BEGIN` and `LTANDROID_DIAG_JSON_END` (`sed -n '/LTANDROID_DIAG_JSON_BEGIN/,/LTANDROID_DIAG_JSON_END/{//!p}'`) before piping to `jq` to print `fsmState`, `lastGateVerdict`, `lastEditOutcome`, and `volatileTextBuffersEmpty`.
    *   `scripts/verify-privacy-invariants.sh`: Scans `**/src/main/**` failing on any match of `android\.util\.Log`, `HttpLoggingInterceptor`, or `QUERY_ALL_PACKAGES`; scans `gradle/libs.versions.toml`, `settings.gradle.kts`, and `**/build.gradle.kts` failing on any match of `com\.google\.devtools\.ksp` or `logging-interceptor`; asserts `android:allowBackup="false"` in `app/src/main/AndroidManifest.xml` and `android:isAccessibilityTool="false"` in `app/src/main/res/xml/accessibility_service_config.xml`; and structurally parses `app/src/main/res/xml/network_security_config.xml` (via Python `xml.etree.ElementTree` or normalized XML check) to verify `<domain-config cleartextTrafficPermitted="false">` encloses `api.languagetoolplus.com` with system CAs only.
*   **Rationale:** Eliminates unpinned zip downloads, `SIGPIPE` aborts, emulator multi-device collisions, and vacuous static checks.

##### 5. `README.md` and `docs/testing/emulator_and_adb_setup.md` (Create)
*   **Type / Scope:** Project and testing documentation.
*   **Proposed Changes:**
    *   `README.md`: Project overview, NixOS (`devenv`) and non-NixOS build instructions, sideload setup including Android 13 vs. 14/15 two-pass Restricted Settings steps, user-supplied backend configuration (Premium vs. Self-Hosted with Tailscale/WireGuard guidance for `http://`), and volatile-memory retention limits under JVM/ART garbage collection.
    *   `docs/testing/emulator_and_adb_setup.md`: Guided setup for `scripts/bootstrap-android-sdk.sh`, KVM acceleration on NixOS, USB/Wireless ADB pairing, `adb reverse tcp:18080 tcp:18080` instructions for simulating `429`/`401`/unreachable responses against a local mock server, and separate checklists for (1) Step 4's Physical-Device Gboard Feasibility Spike (`scripts/run-adb-smoke.sh` `configure`/`replace`/`status`/`reset`) and (2) Step 6's Physical-Device ADB Release Smoke Matrix (full UI, Quick Settings tile, `ACTION_PROCESS_TEXT`, and 9 target apps: Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome, Obsidian).
*   **Rationale:** Documents repeatable contributor setup and clearly separates Step 4 feasibility spike steps from Step 6 release verification.

---

#### Module 1: `:policy-engine` (Pure-JVM Kotlin)

##### 6. `policy-engine/build.gradle.kts` (Create)
*   **Type / Scope:** Pure-JVM Kotlin module (`kotlin("jvm")`, `org.jetbrains.kotlinx.kover`).
*   **Proposed Changes:** Configure JVM 17 toolchain, JUnit 5 (`useJUnitPlatform()`, `junit-jupiter-api`, `junit-jupiter-params`, `junit-jupiter-engine`, `junit-platform-launcher`), and zero Android dependencies.
*   **Rationale:** Enforces compile-time separation of policy logic from Android framework classes.

##### 7. `policy-engine/src/main/kotlin/io/github/clementpoiret/ltandroid/policy/PolicyModels.kt` (Create)
*   **Type / Scope:** Pure-Kotlin semantic policy models.
*   **Proposed Changes:**
    *   `enum class FieldKind { PROSE, PASSWORD, NUMBER, PHONE, DATETIME, URI, EMAIL, UNKNOWN }`
    *   `data class InputContext(val packageName: String?, val editorInfoValid: Boolean, val fieldKind: FieldKind, val noPersonalizedLearning: Boolean, val isEditable: Boolean)` (pure synchronous `EditorInfo` value object; node sensitivity is intentionally absent so callers cannot query `AccessibilityNodeInfo` eagerly).
    *   `data class AppPolicyEntry(val packageName: String, val enabled: Boolean, val forceReadOnly: Boolean, val defaultLanguage: String?, val casualChatPreset: Boolean)`
    *   `data class PolicyConfig(val backendReady: Boolean, val globallyPaused: Boolean, val crashCircuitOpen: Boolean, val securityPackages: Set<String>, val allowlistedPackages: Set<String>)`
    *   `enum class GateVerdict { ALLOWED, DENIED_UNCONFIGURED, DENIED_CRASH_CIRCUIT_OPEN, DENIED_PAUSED, DENIED_SECURITY_PACKAGE, DENIED_NOT_ALLOWLISTED, DENIED_NOT_EDITABLE, DENIED_SENSITIVE_INPUT_TYPE, DENIED_INCOGNITO_IME_FLAG, DENIED_NODE_SENSITIVE }`
*   **Rationale:** Represents synchronous field sensitivity and allowlist configuration as value types independent of Android bitmask literals.

##### 8. `policy-engine/src/main/kotlin/io/github/clementpoiret/ltandroid/policy/InputPolicyEngine.kt` (Create)
*   **Type / Scope:** Pure-Kotlin exclusion gate evaluator.
*   **Proposed Changes:** Implement `fun evaluate(context: InputContext, config: PolicyConfig, isNodeSensitive: () -> Boolean = { false }): GateVerdict` enforcing the 1-to-10 order in Technical Plan Section 4, classifying `!editorInfoValid` and `FieldKind.UNKNOWN` fail-closed as `DENIED_SENSITIVE_INPUT_TYPE` and invoking `isNodeSensitive()` only at Rule 10 after Rules 1–9 succeed.
*   **Rationale:** Guarantees by type signature that focused-node accessibility IPC never executes on non-allowlisted, banking, or sensitive `EditorInfo` fields.

##### 9. `policy-engine/src/test/kotlin/io/github/clementpoiret/ltandroid/policy/InputPolicyEngineTest.kt` (Create)
*   **Type / Scope:** JUnit 5 JVM unit tests.
*   **Proposed Changes:** Parametrized tests verifying all 10 `GateVerdict` precedence rules, null/blank `packageName`, `FieldKind.UNKNOWN` fail-closed behavior, `noPersonalizedLearning = true` (Signal Incognito Keyboard), `securityPackages` overriding `allowlistedPackages`, `!backendReady`, `crashCircuitOpen` preceding `globallyPaused`, and verifying `isNodeSensitive` is never invoked when any of Rules 1–9 denies.
*   **Rationale:** Verifies policy precedence, fail-closed defaults, and zero-IPC short-circuiting on the JVM without an emulator.

---

#### Module 2: `:session-core` (Pure-JVM Kotlin)

##### 10. `session-core/build.gradle.kts` (Create)
*   **Type / Scope:** Pure-JVM Kotlin module (`kotlin("jvm")`, `org.jetbrains.kotlinx.kover`).
*   **Proposed Changes:** Depend on `:policy-engine`, `kotlinx-coroutines-core`, and JUnit 5 + `kotlinx-coroutines-test` (`useJUnitPlatform()`).
*   **Rationale:** Enforces compile-time isolation of session FSM, checking pipeline, and shared domain ports from OkHttp and Android.

##### 11. `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/SessionModels.kt` and `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/Ports.kt` (Create)
*   **Type / Scope:** Pure domain models, backend configuration value types, and port interfaces.
*   **Proposed Changes:**
    *   `SessionModels.kt`:
        *   `enum class AuthType { NONE, BASIC, BEARER, CUSTOM_HEADER }` and `sealed interface BackendProfile { fun profileKey(): String; data object Unconfigured; data object PremiumCloud; data class SelfHosted(val baseUrl: String, val authType: AuthType) }` (zero credentials in `BackendProfile`; `profileKey()` returns `"unconfigured"`, `"premium_cloud"`, or `"self_hosted:$baseUrl:$authType"`).
        *   `sealed interface BackendCredentials { data object None; data class PremiumKey(val username: String, val apiKey: String); data class BasicAuth(val username: String, val password: String); data class BearerToken(val token: String); data class CustomHeader(val headerName: String, val headerValue: String) }` and `enum class CredentialState { LOADED, MISSING, CORRUPTED_REQUIRES_REENTRY }`.
        *   `enum class CheckMode { AUTO, MANUAL }`, `data class LanguageConfig(val language: String = "auto", val preferredVariants: List<String> = listOf("en-US"), val motherTongue: String? = null)`, `enum class DockEdge { LEFT, RIGHT }`, `data class PillAnchor(val edge: DockEdge, val normalizedY: Float)`, and `data class RuntimeSettings(val checkMode: CheckMode, val languageConfig: LanguageConfig, val delimiterDebounceMs: Long, val composingDebounceMs: Long, val minAutoCheckChars: Int, val globallyPaused: Boolean, val crashCircuitAcknowledgedAt: Long, val pillAnchorByOrientation: Map<Int, PillAnchor>)`.
        *   `data class DictionaryEntry(val id: Long, val word: String, val normalizedKey: String, val languageTag: String?, val caseSensitive: Boolean, val createdAt: Long)` and `data class DisabledRuleEntry(val ruleId: String, val scopePackage: String?, val createdAt: Long)`.
        *   `sealed interface AnnotationSegment { data class Text(val value: String) : AnnotationSegment; data class Markup(val value: String, val interpretAs: String) : AnnotationSegment }` and `data class TrimmedWindow(val text: String, val trimStartOffset: Int, val trimEndOffset: Int)`.
        *   `data class CheckRequest(val rawText: String, val segments: List<AnnotationSegment>?, val language: String, val preferredVariants: List<String>, val motherTongue: String?, val disabledCategories: List<String>, val disabledRules: List<String>)`, `data class RawCheckMatch(val offset: Int, val length: Int, val message: String, val shortMessage: String?, val ruleId: String, val issueType: String?, val categoryId: String?, val replacements: List<String>)`, and `data class CheckResponse(val detectedLanguage: String?, val matches: List<RawCheckMatch>, val serverVersion: String?)`.
        *   `enum class ProbeFailureKind { DNS, TIMEOUT_OR_VPN, TLS_OR_CA, REDIRECT_BLOCKED, AUTH_FAILED, HTTP_ERROR, MALFORMED_BODY }` and `data class ConnectionProbeResult(val ok: Boolean, val failureKind: ProbeFailureKind?, val httpStatus: Int?, val serverVersion: String?, val rttMs: Long)`.
        *   `sealed interface GatewayError { data object DnsFailure; data object ConnectTimeout; data object TlsError; data object RedirectBlocked; data object AuthFailed; data object PayloadTooLarge; data class RateLimited(val retryAfterSeconds: Long?); data class ServerError(val code: Int); data object MalformedBody; data object CircuitOpen }` and `sealed interface GatewayResult { data class Success(val response: CheckResponse) : GatewayResult; data class Failure(val error: GatewayError) : GatewayResult }`.
        *   `data class TextSnapshot(val sessionId: String, val documentRevision: Long, val text: String, val windowAbsoluteOffset: Int, val selectionStart: Int, val selectionEnd: Int, val composingStart: Int, val composingEnd: Int)` (all selection/composing indices window-relative; `-1` when absent or outside window).
        *   `data class MatchProposal(val id: String, val windowStart: Int, val windowEnd: Int, val absStart: Int?, val absEnd: Int?, val originalText: String, val leftContext: String, val rightContext: String, val message: String, val shortMessage: String?, val ruleId: String, val issueType: String?, val categoryId: String?, val replacements: List<String>)` (up to 24-code-unit surrogate-safe context snippets; `id = "$ruleId:$windowStart:$windowEnd"`), `data class IgnoredMatchKey(val ruleId: String, val matchedText: String)`, and `sealed interface CheckOutcome { data class Success(val matches: List<MatchProposal>, val detectedLanguage: String?) : CheckOutcome; data object PayloadTooLarge : CheckOutcome; data class Failure(val error: GatewayError) : CheckOutcome }`.
        *   `data class UndoSnapshot(val absStart: Int, val originalText: String, val replacementText: String)`, `enum class FsmState { IDLE, EXCLUDED, DEBOUNCING, CHECKING, READY, ERROR }`, `enum class EditOutcome { APPLIED_VERIFIED, STALE_ABORTED, SURROUNDING_TEXT_NULL, OFFSET_UNKNOWN_MINUS_ONE, UNSAFE_BOUNDARY_ABORTED, SELECTION_NOT_CONFIRMED, COMPOSING_LOCKED, NO_OP_IGNORED, PARTIAL_OR_OFFSET_MISMATCH, CONNECTION_LOST }`.
        *   `sealed interface SessionUiState { data object Hidden; data object Checking; data class ManualPrompt(val codeUnitCount: Int); data class Ready(val matches: List<MatchProposal>, val activeLanguage: String, val languageOptions: List<String>, val undoAvailable: Boolean); data class AllClear(val undoAvailable: Boolean); data class ReadOnlyFallback(val matches: List<MatchProposal>, val activeLanguage: String, val languageOptions: List<String>, val preEditRecoveryText: String?); data class Throttled(val retryAfterSeconds: Long?); data class OfflineError(val retryable: Boolean); data object AuthError }`.
        *   `data class TraceEvent(val timestampMs: Long, val sessionId: String, val checkId: Long, val documentRevision: Long, val fromState: FsmState, val toState: FsmState, val reasonCode: String, val packageOrSentinel: String, val utf16Length: Int, val httpStatus: Int?, val editOutcome: EditOutcome?)`.
    *   `Ports.kt`:
        *   `interface LanguageToolGateway { suspend fun check(request: CheckRequest): GatewayResult; suspend fun testConnection(profile: BackendProfile, credentials: BackendCredentials): ConnectionProbeResult }`.
        *   `interface BackendConfigPort { suspend fun activeProfile(): BackendProfile; suspend fun activeCredentials(): BackendCredentials; fun isBackendReady(): Boolean; fun observeBackendReady(): StateFlow<Boolean>; fun observeCredentialState(): StateFlow<CredentialState>; suspend fun updateBackend(profile: BackendProfile, credentials: BackendCredentials); suspend fun clearCredentials() }`.
        *   `interface EditorBridgePort { suspend fun readSnapshot(sessionId: String, revision: Long): TextSnapshot?; suspend fun applyReplacement(proposal: MatchProposal, replacement: String, originalCaretAbs: Int): EditOutcome; suspend fun applyUndo(undo: UndoSnapshot): EditOutcome }`.
        *   `interface DictionaryRulePort { fun observeDictionary(): StateFlow<List<DictionaryEntry>>; fun observeDisabledRules(): StateFlow<List<DisabledRuleEntry>>; suspend fun addWord(word: String, caseSensitive: Boolean, languageTag: String?); suspend fun removeWord(id: Long); suspend fun disableRule(ruleId: String, scopePackage: String?); suspend fun enableRule(ruleId: String, scopePackage: String?) }`.
        *   `interface AppPolicyPort { fun observePolicies(): StateFlow<Map<String, AppPolicyEntry>>; suspend fun setEnabled(packageName: String, enabled: Boolean); suspend fun setForceReadOnly(packageName: String, forceReadOnly: Boolean); suspend fun setDefaultLanguage(packageName: String, language: String?); suspend fun setCasualChatPreset(packageName: String, enabled: Boolean) }`.
        *   `interface SettingsPort { fun observeRuntimeSettings(): StateFlow<RuntimeSettings>; suspend fun updateCheckingSettings(checkMode: CheckMode, languageConfig: LanguageConfig, delimiterDebounceMs: Long, composingDebounceMs: Long, minAutoCheckChars: Int); suspend fun setGloballyPaused(paused: Boolean); suspend fun setCrashCircuitAcknowledgedAt(timestampMs: Long); suspend fun setPillAnchor(orientation: Int, anchor: PillAnchor) }`.
*   **Rationale:** Declares complete cross-module domain models, non-throwing `GatewayResult`, reactive readiness flows, and atomic backend mutation ports with zero OkHttp or Android coupling.

##### 12. `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/WordNormalizer.kt`, `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/WindowTrimmer.kt`, `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/MarkupMasker.kt` (Create)
*   **Type / Scope:** Pure-Kotlin text normalization, boundary trimming, and LanguageTool `data` markup tokenization.
*   **Proposed Changes:**
    *   `WordNormalizer`: Normalizes words via `java.text.Normalizer.normalize(word, Form.NFC)`, replaces typographic apostrophes (`\u2018`, `\u2019`, `\u02BC`, `\uFF07`) with ASCII `'`, and applies `lowercase(Locale.ROOT)` when `caseSensitive == false`.
    *   `WindowTrimmer`: Given `TextSnapshot`, returns `TrimmedWindow(text, trimStartOffset, trimEndOffset)` trimming leading truncated text up to first `\n` when `windowAbsoluteOffset > 0` (clamped `trimStartOffset <= selectionStart`) and trailing truncated text after last `\n` when `text.length - selectionEnd >= 2000` (clamped `trimEndOffset >= selectionEnd`), falling back to sentence/whitespace delimiters or returning untrimmed bounds when no delimiter exists inside the clamp.
    *   `MarkupMasker`: Tokenizes `trimmedText` in precedence order (fenced code > inline code > Markdown link `[label](url)` keeping `label` as `text` > URL > `@mention`/`#channel` > `\uFFFC`) into `List<AnnotationSegment>` enforcing `concat(value) == trimmedText` verbatim (`interpretAs = " "` for fenced blocks/`\uFFFC`; `"Alice"` for `@mentions`; `"word"` for inline code/URLs/`#channels`), returning masked raw ranges for overlap filtering.
*   **Rationale:** Centralizes word normalization, cursor-clamped boundary trimming, and UTF-16-offset-preserving LanguageTool `data` tokenization.

##### 13. `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/MatchVerifier.kt`, `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/MatchPostProcessor.kt`, `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/LanguageResolver.kt`, `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/CheckPipeline.kt` (Create)
*   **Type / Scope:** Stateless checking pipeline, pre-write verifier, dictionary/rule filter, and language resolver.
*   **Proposed Changes:**
    *   `MatchVerifier`: Verifies `freshSnapshot.windowAbsoluteOffset >= 0` and non-null `proposal.absStart`/`absEnd`, resolves `freshStart = proposal.absStart - freshSnapshot.windowAbsoluteOffset` and `freshEnd = proposal.absEnd - freshSnapshot.windowAbsoluteOffset`, asserts `0 <= freshStart <= freshEnd <= freshSnapshot.text.length`, checks safe UTF-16 surrogate boundaries (`!isLowSurrogate` at `freshStart` and at `freshEnd` when `< length`) and absence of `\uFFFC` inside `[freshStart, freshEnd)`, and compares `freshSnapshot.text.substring(freshStart, freshEnd) == proposal.originalText`. Implements `shiftRemainingMatches` with half-open `[start, end)` overlap removal shifting both `windowStart`/`windowEnd` and `absStart`/`absEnd` by `delta`.
    *   `MatchPostProcessor`: Filters spelling matches (`issueType == "misspelling"` or `categoryId == "TYPOS"`) via `WordNormalizer` matching `languageTag == null` or active/detected language; filters `disabledRules` (`scopePackage == null` or active package); filters volatile `"Ignore once"` entries keyed by `IgnoredMatchKey(ruleId, matchedText)`.
    *   `LanguageResolver`: Resolves `Session Quick-Switch` > `Per-App Default` > `Global LanguageConfig`; derives bounded chip options (`"Auto"` followed by up to 4 deduplicated tags ordered by active session override -> per-app `defaultLanguage` -> `preferredVariants` -> `motherTongue`); maps `casualChatPreset` to `disabledCategories = listOf("CASING")`.
    *   `CheckPipeline`: Stateless `suspend fun checkText(windowText: String, trimStartOffset: Int = 0, trimEndOffset: Int = windowText.length, windowAbsoluteOffset: Int = -1, activePackage: String?, sessionLanguageOverride: String?, appPolicy: AppPolicyEntry?, settings: RuntimeSettings, dictionary: List<DictionaryEntry>, disabledRules: List<DisabledRuleEntry>, ignoredKeys: Set<IgnoredMatchKey>): CheckOutcome`. Enforces the 60,000-UTF-16-code-unit cap (`PayloadTooLarge`); validates every server `RawCheckMatch` (`0 <= offset`, `length > 0`, `offset + length <= trimmedText.length`, non-split UTF-16 surrogate bounds), dropping malformed or markup/`\uFFFC`-overlapping matches; rebases offsets to `windowStart = trimStartOffset + offset`, `windowEnd = windowStart + length`, and `absStart`/`absEnd` when `windowAbsoluteOffset >= 0`; and extracts up to 24-code-unit `leftContext`/`rightContext` snippets snapped outside UTF-16 surrogate pairs.
*   **Rationale:** Shares coordinate rebasing, malformed-match defense, and local filtering cleanly across ambient sessions and `ProcessTextActivity`.

##### 14. `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/SessionController.kt` and `session-core/src/main/kotlin/io/github/clementpoiret/ltandroid/session/VolatileTraceRingBuffer.kt` (Create)
*   **Type / Scope:** Single-writer 6-state FSM actor and metadata ring buffer (accepting injected `CoroutineDispatcher` and monotonic clock `() -> Long` for deterministic JVM testing).
*   **Proposed Changes:**
    *   `SessionController`:
        *   Exposes public commands `onStartInput`, `onSelectionUpdated`, `onFinishInput`, `onScreenOff`, `onServiceUnbound`, `onManualCheck`, `onApplyReplacement`, `onUndo`, `onSelectLanguage`, `onIgnoreOnce`, `onAddToDictionary`, `onDisableRule`, `onSwipeDismiss`, `onRetry`, and `onForceReadOnlyToggled`.
        *   Implements the 6-state FSM (`IDLE`, `EXCLUDED`, `DEBOUNCING`, `CHECKING`, `READY`, `ERROR`), `(sessionId, checkId, documentRevision)` cancellation, and composition-aware debounce (`600 ms` delimiter / `1,200 ms` active composing).
        *   Computes the 3-tuple deduplication key `(SHA-256(trimmedWindow), resolvedLanguage, ruleConfigHash)` where `ruleConfigHash` hashes `(profileKey, casualChatPreset, motherTongue, preferredVariantsWhenAuto, sortedDisabledRuleIds)`.
        *   Observes `DictionaryRulePort`, `AppPolicyPort`, and `SettingsPort` flows to re-filter active in-RAM matches locally without network requests.
        *   Handles `CheckMode.MANUAL` (`ManualPrompt` until pill tap or 60 s idle), 60-second idle TTL returning to `IDLE`, 1.5-second `AllClear` badge after manual zero-match checks or final fixes (auto-hiding on background zero-match checks), default `60 s` cooldown when `HTTP 429` omits `Retry-After`, post-Undo immediate re-check, `PARTIAL_OR_OFFSET_MISMATCH` pre-edit copy recovery, horizontal swipe-dismiss to `EXCLUDED` (cancelling HTTP and releasing buffers), and `isVolatileMemoryEmpty(): Boolean`.
    *   `VolatileTraceRingBuffer`: Bounded 100-entry FIFO ring buffer redacting every denied `GateVerdict`'s `packageName` to a sentinel (`DENIED_NOT_ALLOWLISTED` -> `<non-allowlisted>`, `DENIED_SECURITY_PACKAGE` -> `<security-pkg>`, `DENIED_INCOGNITO_IME_FLAG` -> `<incognito>`, `DENIED_SENSITIVE_INPUT_TYPE`/`DENIED_NODE_SENSITIVE` -> `<sensitive-field>`, `DENIED_UNCONFIGURED`/`DENIED_CRASH_CIRCUIT_OPEN`/`DENIED_PAUSED`/`DENIED_NOT_EDITABLE` -> `<denied-state>`).
*   **Rationale:** Isolates session transitions, cancellation, timers, and volatile-reference clearing behind injected dispatchers and clocks for deterministic JVM tests.

##### 15. `session-core/src/test/kotlin/io/github/clementpoiret/ltandroid/session/WordNormalizerTest.kt`, `WindowTrimmerTest.kt`, `MarkupMaskerTest.kt`, `MatchVerifierTest.kt`, `MatchPostProcessorTest.kt`, `LanguageResolverTest.kt`, `CheckPipelineTest.kt`, `SessionControllerTest.kt` (Create)
*   **Type / Scope:** JUnit 5 + `kotlinx-coroutines-test` JVM unit tests (`:session-core:test`).
*   **Proposed Changes:**
    *   Test NFC/apostrophe/case normalization, cursor-clamped boundary trimming, `concat(text + markup) == raw` invariant, markup-overlap dropping, emoji surrogate pairs, and `\uFFFC` handling.
    *   Test re-read coordinate rebasing (`absStart - freshSnapshot.windowAbsoluteOffset`), verbatim verification vs. `STALE_ABORTED`, half-open offset shifting, dictionary/disabled-rule/`Ignore once` filtering, language resolution precedence + 4-chip ordering, and `CheckPipeline` 60,000-code-unit cap + malformed server match bounds + surrogate-safe snippet slicing.
    *   Test 1-step Undo + post-Undo re-check, `AllClear` vs. auto-hide zero-match behavior, 60 s idle TTL, `CheckMode.MANUAL`, horizontal swipe-dismiss buffer release, 3-tuple deduplication key, reactive local match re-filtering, all 9 denied-verdict sentinel redactions, and `isVolatileMemoryEmpty() == true` across every exit trigger.
*   **Rationale:** Verifies core checking, rebasing, filtering, redaction, and buffer-clearing invariants on the JVM without an emulator.

---

#### Module 3: `:lt-transport` (Pure-JVM Kotlin)

##### 16. `lt-transport/build.gradle.kts` (Create)
*   **Type / Scope:** Pure-JVM Kotlin module (`kotlin("jvm")`, `kotlin("plugin.serialization")`, `org.jetbrains.kotlinx.kover`).
*   **Proposed Changes:** Depend on `:session-core`, `com.squareup.okhttp3:okhttp:4.12.0`, `kotlinx-coroutines-core`, `kotlinx-serialization-json`, and `com.squareup.okhttp3:mockwebserver:4.12.0` + JUnit 5 (`useJUnitPlatform()`) for tests.
*   **Rationale:** Isolates HTTP serialization, URL normalization, timeouts, and exponential circuit breaking behind `LanguageToolGateway`.

##### 17. `lt-transport/src/main/kotlin/io/github/clementpoiret/ltandroid/transport/UrlNormalizer.kt` and `lt-transport/src/main/kotlin/io/github/clementpoiret/ltandroid/transport/LanguageToolDtos.kt` (Create)
*   **Type / Scope:** Base URL normalizer and unknown-key-tolerant `/v2/check` JSON DTOs.
*   **Proposed Changes:**
    *   `UrlNormalizer`: Trims whitespace, requires `http` or `https` scheme with a non-empty host (throwing `IllegalArgumentException` otherwise), and strips trailing `/`, trailing `/v2/check`, and trailing `/v2` while preserving custom reverse-proxy subpaths before appending `/v2/check`.
    *   `LanguageToolDtos.kt`: `@Serializable` DTOs (`LtCheckResponseDto`, `LtSoftwareDto`, `LtLanguageDto`, `LtDetectedLanguageDto`, `LtMatchDto`, `LtReplacementDto`, `LtRuleDto`, `LtCategoryDto`, `LtAnnotationDocumentDto`, `LtAnnotationItemDto`) configured with `Json { ignoreUnknownKeys = true; isLenient = false; explicitNulls = false }` (preventing `"markup": null` HTTP 400 errors), mapping non-JSON reverse-proxy HTML error bodies to typed `GatewayError` values.
*   **Rationale:** Prevents `/v2/v2/check` and `/v2/check/v2/check` URL defects, avoids null-key JSON serialization errors, and maps proxy error pages to typed gateway errors.

##### 18. `lt-transport/src/main/kotlin/io/github/clementpoiret/ltandroid/transport/TransportCircuitBreaker.kt` and `lt-transport/src/main/kotlin/io/github/clementpoiret/ltandroid/transport/LanguageToolClient.kt` (Create)
*   **Type / Scope:** Exponential-backoff circuit breaker and unified OkHttp `LanguageToolGateway` implementation.
*   **Proposed Changes:**
    *   `TransportCircuitBreaker`: Accepts an injected monotonic clock `() -> Long`, bypasses `BackendProfile.PremiumCloud`, trips after 3 consecutive self-hosted `IOException` or HTTP `502`/`503`/`504` errors (`400`/`401`/`403`/`413`/`500` do not trip), applies bounded exponential cooldown (`30 s -> 60 s -> 2 min -> 5 min -> 15 min`), enforces single-probe half-open state, and exposes immediate `reset()` on network change or manual pill retry.
    *   `LanguageToolClient`: Shares one base singleton `OkHttpClient` (`cache(null)`, `followRedirects(false)`, `followSslRedirects(false)`, zero body logging) via `.newBuilder()` for profile timeouts (`2 s` connect / `8 s` read / `10 s` call for self-hosted; `5 s` connect / `10 s` read / `15 s` call for Premium). Sends `data` when `request.segments` contains at least one `Markup` segment and `text` otherwise (never both); sends `preferredVariants` only when `language == "auto"`; passes comma-separated `disabledRules` and `disabledCategories`; parses `Retry-After` (delta-seconds or RFC 7231 HTTP-date clamped to `[1 s, 300 s]`); cancels OkHttp `Call` immediately on coroutine cancellation; returns `GatewayResult`; and implements single-request `testConnection()` via synthetic `POST /v2/check` (`language = "en-US"`, `text = "This is a tset."`, including auth) returning `ConnectionProbeResult`.
*   **Rationale:** Bounds retries against unreachable self-hosted servers, blocks HTTP redirects, enforces LanguageTool parameter exclusivity, and cancels in-flight calls on coroutine cancellation.

##### 19. `lt-transport/src/test/kotlin/io/github/clementpoiret/ltandroid/transport/LanguageToolClientTest.kt` and `lt-transport/src/test/kotlin/io/github/clementpoiret/ltandroid/transport/TransportCircuitBreakerTest.kt` (Create)
*   **Type / Scope:** JUnit 5 JVM + `MockWebServer` tests (`:lt-transport:test`).
*   **Proposed Changes:** Verify URL normalization (with/without `/v2`, `/v2/check`, subpaths, and invalid schemes), Premium form auth, Self-Hosted Basic/Bearer/custom headers, `data`-vs-`text` exclusivity and omission of null JSON keys, `preferredVariants` omitted on fixed languages, `disabledRules`/`disabledCategories` forwarding, 301/302 redirect blocking, `401`/`413`/`429` (`Retry-After` integer and HTTP-date parsing), HTML `502` error bodies, coroutine cancellation aborting in-flight calls, circuit-breaker `IOException` and `502`/`503`/`504` tripping vs. `401`/`500` non-tripping, deterministic clock-driven exponential backoff + reset, and single-request `testConnection()` `software.version` extraction.
*   **Rationale:** Exercises the complete HTTP wire contract and circuit-breaker timing deterministically against local `MockWebServer`.

---

#### Module 4: `:storage-local` (Android Library)

##### 20. `storage-local/build.gradle.kts` and `storage-local/src/main/AndroidManifest.xml` (Create)
*   **Type / Scope:** Android library module (`com.android.library`, `kotlin("android")`, `kotlin("plugin.serialization")`).
*   **Proposed Changes:**
    *   `storage-local/build.gradle.kts`: Configure `minSdk = 33`, `compileSdk = 35`, `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`, depending only on `:policy-engine`, `:session-core`, `androidx.datastore:datastore:1.1.4`, `com.google.crypto.tink:tink-android:1.16.0`, `kotlinx-serialization-json`, `kotlinx-coroutines-android`, and `androidTestImplementation` JUnit 4 + AndroidX Test + `kotlinx-coroutines-test` (zero `:lt-transport`, zero OkHttp, zero Room, zero KSP).
    *   `storage-local/src/main/AndroidManifest.xml`: Minimal library `<manifest />`.
*   **Rationale:** Decouples local persistence from HTTP transport while implementing `:session-core`'s storage ports.

##### 21. `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/SettingsModels.kt` and `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/SettingsStore.kt` (Create)
*   **Type / Scope:** Versioned typed Jetpack DataStore (`context.dataStoreFile("settings_v1.json")`) implementing `SettingsPort`.
*   **Proposed Changes:** Define internal `@Serializable` `AppSettingsDto` (`schemaVersion = 1`, `backendProfileDto` with zero credentials, `globallyPaused = false`, `crashCircuitAcknowledgedAt = 0L`, `languageConfigDto`, `checkMode = AUTO`, `delimiterDebounceMs = 600L`, `composingDebounceMs = 1200L`, `minAutoCheckChars = 5`, `pillAnchorByOrientation`) mapped to `:session-core` domain types. Serialize via `Json { ignoreUnknownKeys = true }`, catching `SerializationException` and `IllegalArgumentException` inside `Serializer.readFrom()` and rethrowing `CorruptionException` so `ReplaceFileCorruptionHandler` resets cleanly to `Unconfigured` defaults.
*   **Rationale:** Prevents corrupt JSON preference files from crashing startup while keeping the DataStore path aligned with `data_extraction_rules.xml`.

##### 22. `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/CredentialStore.kt` (Create)
*   **Type / Scope:** Tink AEAD encrypted credential store (`context.dataStoreFile("credentials_v1.enc")`) and `BackendConfigRepository` collaborating with `SettingsStore` to implement `BackendConfigPort`.
*   **Proposed Changes:**
    *   Call `AeadConfig.register()` and wrap `AndroidKeysetManager` (`prefFileName = "ltandroid_tink_keyset_prefs"`, `keysetName = "ltandroid_cred_keyset"`, `KeyTemplates.get("AES256_GCM")`, `masterKeyUri = "android-keystore://ltandroid_cred_master_key"`) inside a synchronized `@Volatile` `Aead` holder obtaining `keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)`.
    *   Encrypt `@Serializable` `StoredCredentialsEnvelope(val boundProfileKey: String, val credentials: BackendCredentialsDto)` using fixed domain-separation AAD `"ltandroid.credentials.v1:credentials_v1.enc".encodeToByteArray()`.
    *   Implement two-layer recovery: (a) if `AndroidKeysetManager` initialization throws `GeneralSecurityException` or `IOException` (covering Tink's shaded `com.google.crypto.tink.shaded.protobuf.InvalidProtocolBufferException`), wipe `ltandroid_tink_keyset_prefs`, delete Keystore alias `ltandroid_cred_master_key`, delete `credentials_v1.enc`, regenerate the keyset and `@Volatile` `Aead`, and emit `CredentialState.CORRUPTED_REQUIRES_REENTRY`; (b) inside `Serializer.readFrom()`, catch `GeneralSecurityException`, `IOException`, and `SerializationException` and rethrow `CorruptionException` so `ReplaceFileCorruptionHandler` executes the same full reset.
    *   Implement `BackendConfigPort` (`observeBackendReady()`, `observeCredentialState()`, atomic `updateBackend(profile, credentials)`, `clearCredentials()`), treating any decrypted envelope whose `boundProfileKey != activeProfile.profileKey()` as `CredentialState.MISSING` (`BackendCredentials.None`).
*   **Rationale:** Recovers cleanly from Keystore or ciphertext corruption without false AAD wipes on settings edits, and cryptographically prevents credentials from being sent to a different endpoint.

##### 23. `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/LtLocalDatabase.kt`, `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/LocalRepositories.kt`, `storage-local/src/main/kotlin/io/github/clementpoiret/ltandroid/storage/SettingsBackupCodec.kt` (Create)
*   **Type / Scope:** Raw `SQLiteOpenHelper` (`lt_local.db`, schema v1), reactive repositories (`DictionaryRulePort`, `AppPolicyPort`), and JSON backup codec.
*   **Proposed Changes:**
    *   `LtLocalDatabase`: Calls `setWriteAheadLoggingEnabled(true)` in `init`, creates `personal_dictionary`, `app_policies`, and `disabled_rules` plus unique expression indexes `CREATE UNIQUE INDEX idx_dict_lookup` and `CREATE UNIQUE INDEX idx_disabled_rules_unique` matching Technical Plan Section 6, maintains a numbered `MIGRATIONS` dispatcher, and runs all queries on `Dispatchers.IO`.
    *   `LocalRepositories`: Uses parameterized queries with `use {}` cursor cleanup, shared `WordNormalizer` (`languageTag = null` default), `SQLiteDatabase.CONFLICT_IGNORE` for `personal_dictionary` and `disabled_rules` inserts, `SQLiteDatabase.CONFLICT_REPLACE` for `app_policies`, complete CRUD mutations (`DictionaryRulePort` / `AppPolicyPort`), and `MutableStateFlow` backing caches refreshed after every write/import.
    *   `SettingsBackupCodec`: Exports/imports `@Serializable` `SettingsBackupEnvelope(backupSchemaVersion = 1, settings, dictionary, appPolicies, disabledRules)` excluding credentials. Import captures the current DataStore snapshot in memory, writes imported DataStore settings (`globallyPaused = false`), clears `CredentialStore` whenever `importedProfile.profileKey() != previousProfile.profileKey()` (preserving credentials on same-profile dictionary restores while requiring re-entry on fresh installs or changed endpoints), executes a `BEGIN IMMEDIATE ... COMMIT` replace-all SQLite transaction (rolling DataStore back to the prior snapshot if SQLite throws), and refreshes all repository `MutableStateFlow` caches.
*   **Rationale:** Offloads SQLite I/O to `Dispatchers.IO` in WAL mode with deterministic conflict policies, explicit migrations, reactive caches, and credential-safe backup portability.

##### 24. `storage-local/src/androidTest/kotlin/io/github/clementpoiret/ltandroid/storage/SettingsStoreTest.kt`, `LtLocalDatabaseTest.kt`, `CredentialStoreTest.kt`, `SettingsBackupCodecTest.kt` (Create)
*   **Type / Scope:** JUnit 4 + AndroidX Test + `kotlinx-coroutines-test` instrumented tests (`:storage-local:connectedDebugAndroidTest`).
*   **Proposed Changes:** Verify DataStore defaults and corruption recovery; SQLite CRUD, case-sensitive vs. case-insensitive index uniqueness (`"apple"`/`"Apple"` coexistence), `CONFLICT_IGNORE`/`CONFLICT_REPLACE`, synthetic `1 -> 2` migration dispatcher test, and `MutableStateFlow` refresh; Tink AEAD round-trip, `boundProfileKey` mismatch rejection, and corrupted keyset/ciphertext recovery; and replace-all export/import, profile-changed credential clearing vs. same-profile credential preservation, and DataStore rollback on simulated SQLite error.
*   **Rationale:** Verifies Android Keystore, Tink, DataStore, and SQLite behavior on an emulator or device.

---

#### Module 5: `:editor-bridge` (Android Library)

##### 25. `editor-bridge/build.gradle.kts` and `editor-bridge/src/main/AndroidManifest.xml` (Create)
*   **Type / Scope:** Android library module (`com.android.library`, `kotlin("android")`).
*   **Proposed Changes:**
    *   `editor-bridge/build.gradle.kts`: Configure `minSdk = 33`, `compileSdk = 35`, depending on `:policy-engine`, `:session-core`, `kotlinx-coroutines-android`, and JUnit 4 + `kotlinx-coroutines-test` for JVM unit tests (`testDebugUnitTest`).
    *   `editor-bridge/src/main/AndroidManifest.xml`: Minimal library `<manifest />`.
*   **Rationale:** Isolates Android 13+ `AccessibilityInputConnection` and OS metadata inspection behind pure-Kotlin ports and seams.

##### 26. `editor-bridge/src/main/kotlin/io/github/clementpoiret/ltandroid/bridge/AccessibilityInputBridge.kt` (Create)
*   **Type / Scope:** `AccessibilityInputConnection` adapter implementing `EditorBridgePort`.
*   **Proposed Changes:**
    *   Define pure-Kotlin internal adapter seams (`internal interface RawInputConnection`, `internal data class RawSurroundingText(val text: String, val selectionStart: Int, val selectionEnd: Int, val offset: Int)`) plus injected `CoroutineDispatcher` and monotonic clock `() -> Long` so core state logic runs on the JVM without Robolectric.
    *   Wrap top-level `android.accessibilityservice.InputMethod` callbacks (`onStartInput`, `onUpdateSelection`, `onFinishInput`).
    *   Execute `getSurroundingText(2000, 2000, 0)` through a single-flight `AtomicBoolean` (`readInFlight`) + `pendingReread` dirty flag on `Dispatchers.IO` with `withTimeoutOrNull(200)`, converting document-absolute `onUpdateSelection` composing indices into window-relative `TextSnapshot` offsets.
    *   In `onUpdateSelection`, complete any pending 150 ms `setSelection` confirmation waiter **before** evaluating `mutationEpoch` (300 ms suppression of downstream `SessionController` forwarding).
    *   Execute Tier A writes across API 33–35 via: (a) active-composing exact-span single-IPC `commitText(replacement, 1, null)`, (b) non-composing `setSelection(absStart, absEnd)` + 150 ms selection confirmation + `commitText(replacement, 1, null)`, or (c) `COMPOSING_LOCKED` abort on partial composing overlap.
    *   Restore caret (`originalCaret + delta` when upstream; `originalCaret` when downstream; `absStart + replacement.length` when `originalCaret in (absStart + 1) until absEnd`), run a 50 ms settling / 250 ms max post-write read-back returning `EditOutcome`, and implement `applyUndo(undoSnapshot)` with verbatim pre-check of `undo.replacementText` at `[undo.absStart, undo.absStart + undo.replacementText.length)` and caret restoration.
*   **Rationale:** Avoids `AccessibilityInputConnection` race conditions and main-thread ANRs while keeping IPC orchestration testable on the JVM.

##### 27. `editor-bridge/src/main/kotlin/io/github/clementpoiret/ltandroid/bridge/SystemContextInspector.kt` (Create)
*   **Type / Scope:** OS metadata decoder, security-package resolver, IME geometry reader, and crash-history evaluator.
*   **Proposed Changes:**
    *   Expose pure-Kotlin internal seams (`internal data class ProcessExitRecord(val reason: Int, val timestampMs: Long)`, `internal fun decodeFieldKind(inputType: Int): FieldKind`, `internal fun decodeEditorInfo(packageName: String?, inputType: Int, imeOptions: Int): InputContext`, and `internal fun evaluateCrashCircuit(records: List<ProcessExitRecord>, acknowledgedAtMs: Long): Boolean`).
    *   Decode `EditorInfo.inputType` by checking `inputType == InputType.TYPE_NULL` (`isEditable = false`) and switching on `inputType and InputType.TYPE_MASK_CLASS` first, then `inputType and InputType.TYPE_MASK_VARIATION`: `TYPE_CLASS_NUMBER` (`TYPE_NUMBER_VARIATION_PASSWORD` -> `PASSWORD`, else `NUMBER`), `TYPE_CLASS_PHONE` -> `PHONE`, `TYPE_CLASS_DATETIME` -> `DATETIME`, `TYPE_CLASS_TEXT` (`TYPE_TEXT_VARIATION_PASSWORD`/`TYPE_TEXT_VARIATION_VISIBLE_PASSWORD`/`TYPE_TEXT_VARIATION_WEB_PASSWORD` -> `PASSWORD`, `TYPE_TEXT_VARIATION_URI` -> `URI`, `TYPE_TEXT_VARIATION_EMAIL_ADDRESS`/`TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS` -> `EMAIL`, else `PROSE`), any other class -> `UNKNOWN`; decode `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`.
    *   Provide `fun isFocusedNodeSensitive(service: AccessibilityService): Boolean` invoked lazily only at Policy Rule 10, checking `AccessibilityNodeInfo.isPassword()`, password variations in `getInputType()`, and `isAccessibilityDataSensitive()` on API 34+.
    *   Query installed security packages using `PackageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0L))` with `"android.view.InputMethod"`, `"android.service.autofill.AutofillService"`, and `"android.service.credentials.CredentialProviderService"` (API 34+).
    *   Read active `TYPE_INPUT_METHOD` window bounds from `AccessibilityService.getWindows()` and evaluate `ActivityManager.getHistoricalProcessExitReasons()` by filtering `REASON_CRASH`/`REASON_CRASH_NATIVE`/`REASON_ANR` exits with `timestamp > crashCircuitAcknowledgedAt`, sorting timestamps ascending (`sorted()`), and checking `t[i + 2] - t[i] <= 60_000L`.
*   **Rationale:** Keeps Android constant decoding, lazy node inspection, and reverse-chronological exit-reason normalization isolated and JVM-testable.

##### 28. `editor-bridge/src/test/kotlin/io/github/clementpoiret/ltandroid/bridge/SystemContextInspectorTest.kt` and `editor-bridge/src/test/kotlin/io/github/clementpoiret/ltandroid/bridge/AccessibilityInputBridgeTest.kt` (Create)
*   **Type / Scope:** JUnit 4 + `kotlinx-coroutines-test` JVM unit tests (`:editor-bridge:testDebugUnitTest`).
*   **Proposed Changes:** Test all `InputType` class-then-variation decodings (including `TYPE_NUMBER_VARIATION_PASSWORD`, `TYPE_NULL`, and unknown masks), `IME_FLAG_NO_PERSONALIZED_LEARNING`, descending-order `ProcessExitRecord` sliding-window crash evaluation (verifying 3 crashes spread > 60 s do not trip while 3 crashes within 60 s latch past wall-clock expiry), single-flight IO timeout coalescing, window-relative composing offset conversion, selection-waiter resolution preceding `mutationEpoch`, active-composing single-IPC `commitText`, `SELECTION_NOT_CONFIRMED` timeout, upstream/downstream/inside-span caret restoration, and `applyUndo` verbatim verification.
*   **Rationale:** Verifies sensitivity decoding, crash-window math, and IPC write-path state handling on the JVM without Robolectric.

---

#### Module 6: `:app` (Android Application)

##### 29. `app/build.gradle.kts` and `app/lint.xml` (Create)
*   **Type / Scope:** Application module build script (`com.android.application`, `kotlin("android")`, `kotlin("plugin.compose")`, `kotlin("plugin.serialization")`) and Android Lint configuration.
*   **Proposed Changes:**
    *   `app/build.gradle.kts`: Set `namespace` and `applicationId = "io.github.clementpoiret.ltandroid"`, `minSdk = 33`, `targetSdk = 35`, `compileSdk = 35`, `buildFeatures { compose = true }`, `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`. Configure `debug` (`applicationIdSuffix = ".debug"`), `release` (R8 enabled; release signing configured conditionally when `LT_KEYSTORE_PATH` is set alongside `LT_KEYSTORE_PASSWORD`, `LT_KEY_ALIAS`, and `LT_KEY_PASSWORD`), and `beta` (`initWith(getByName("release"))`, `applicationIdSuffix = ".beta"`, `matchingFallbacks += listOf("release")`, falling back to debug signing when `LT_KEYSTORE_PATH` is unset; share `src/release/kotlin` in `sourceSets.named("beta")` so `beta` gets the no-op `DebugSpikeHook`). Depend on all five internal modules, Compose BOM (`ui`, `material3`, `material-icons-core`, `ui-tooling-preview`), `activity-compose`, `lifecycle-runtime-ktx`, `savedstate-ktx`, `kotlinx-serialization-json`, `kotlinx-coroutines-android`, `testImplementation` (`junit:4.13.2`, `kotlinx-coroutines-test`), and `androidTestImplementation` (`androidx.test:runner`, `androidx.test:core-ktx`, `androidx.test.ext:junit`, `junit:4.13.2`, `kotlinx-coroutines-test`, `mockwebserver`, `uiautomator`).
    *   `app/lint.xml`: Suppress `InsecureBaseConfiguration` and `AcceptsUserCertificates` strictly on `src/main/res/xml/network_security_config.xml` (intentional self-hosted base-config rule).
*   **Rationale:** Fixes the release `applicationId` for sideload upgrades, isolates `debug`/`beta` builds via `applicationIdSuffix` with valid AGP fallbacks and release-only `DebugSpikeHook` exclusion, and keeps `lintDebug` passing.

##### 30. `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/accessibility_service_config.xml`, `app/src/main/res/xml/network_security_config.xml`, `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`, `app/src/main/res/drawable/ic_qs_pause.xml`, `app/src/main/res/drawable/ic_launcher_foreground.xml`, `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`, `app/proguard-rules.pro` (Create)
*   **Type / Scope:** Manifest, security/accessibility XML, Android resources, and R8 keep rules.
*   **Proposed Changes:**
    *   `AndroidManifest.xml`: Declare `INTERNET`, `ACCESS_NETWORK_STATE`, `android:name=".LTAndroidApplication"`, `android:icon="@mipmap/ic_launcher"`, `android:allowBackup="false"`, `android:dataExtractionRules`, `android:networkSecurityConfig`, `<queries>` intents (`android.intent.action.MAIN` + `CATEGORY_LAUNCHER`, `android.service.autofill.AutofillService`, `android.service.credentials.CredentialProviderService`, `android.view.InputMethod`), and components:
        *   `.LTAndroidAccessibilityService` (`android:exported="true"`, `android:label="@string/accessibility_service_label"`, `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`, `<intent-filter><action android:name="android.accessibilityservice.AccessibilityService" /></intent-filter>`, `<meta-data android:name="android.accessibilityservice" android:resource="@xml/accessibility_service_config" />`).
        *   `.processtext.ProcessTextActivity` (`android:exported="true"`, `android:label="@string/process_text_label"` (`"Check with LanguageTool"`), `android:excludeFromRecents="true"`, `android:theme="@style/Theme.LTAndroid.TranslucentBottomSheet"`, `<intent-filter>` for `ACTION_PROCESS_TEXT`, `CATEGORY_DEFAULT`, `mimeType="text/plain"`).
        *   `.tile.PauseQuickSettingsTileService` (`android:exported="true"`, `android:label="@string/qs_tile_label"`, `android:icon="@drawable/ic_qs_pause"`, `android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"`, `<intent-filter><action android:name="android.service.quicksettings.action.QS_TILE" /></intent-filter>`, `<meta-data android:name="android.service.quicksettings.ACTIVE_TILE" android:value="true" />`).
        *   `.ui.MainActivity` (`android:exported="true"`, `android:launchMode="singleTop"`, launcher intent-filter and `<intent-filter><action android:name="android.service.quicksettings.action.QS_TILE_PREFERENCES" /><category android:name="android.intent.category.DEFAULT" /></intent-filter>`).
    *   `accessibility_service_config.xml`: Omit `android:accessibilityEventTypes` (defaults to `0`); set `android:isAccessibilityTool="false"`, `android:accessibilityFlags="flagInputMethodEditor|flagRetrieveInteractiveWindows"`, `android:canRetrieveWindowContent="true"`, `android:accessibilityFeedbackType="feedbackGeneric"`, and `android:description="@string/accessibility_service_description"`.
    *   `network_security_config.xml`: Restrict `api.languagetoolplus.com` (`includeSubdomains="true"`) to `cleartextTrafficPermitted="false"` and `<certificates src="system" />` only; `<base-config cleartextTrafficPermitted="true">` trusting `<certificates src="system" />` and `<certificates src="user" />`.
    *   `data_extraction_rules.xml`: Exclude `<exclude domain="file" path="datastore/credentials_v1.enc" />` and `<exclude domain="sharedpref" path="ltandroid_tink_keyset_prefs.xml" />` in both `<cloud-backup>` and `<device-transfer>`.
    *   `strings.xml`, `themes.xml`, `ic_qs_pause.xml`, `ic_launcher_foreground.xml`, `ic_launcher.xml`, `proguard-rules.pro`: Define UI strings, platform XML themes (`parent="android:Theme.DeviceDefault.DayNight"` for the app theme and `parent="android:Theme.Material.Light.NoActionBar"` with `android:windowIsTranslucent="true"` and transparent `android:windowBackground` for `Theme.LTAndroid.TranslucentBottomSheet`, avoiding AppCompat/MDC dependencies), Quick Settings and adaptive launcher vector icons, and R8 keep rules for `@Serializable` DTOs, Tink Keystore classes, and `LTAndroidAccessibilityService`.
*   **Rationale:** Satisfies Android 13–15 exported service binding, active Quick Settings tile updates, platform theme linking without AppCompat, domain-scoped TLS rules, and R8 keep rules.

##### 31. `app/src/debug/kotlin/io/github/clementpoiret/ltandroid/debug/DebugSpikeHook.kt` and `app/src/release/kotlin/io/github/clementpoiret/ltandroid/debug/DebugSpikeHook.kt` (Create)
*   **Type / Scope:** Debug-only Checkpoint B spike command handler invoked from `LTAndroidAccessibilityService.dump()` (no-op in `release` and `beta` builds; zero exported broadcast receiver).
*   **Proposed Changes:**
    *   `src/debug/.../DebugSpikeHook.kt`: Asserts `(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0` and handles `dumpsys` argument commands executed synchronously on the Binder thread (with `withTimeout(1500)` on `Dispatchers.IO`): `spike-configure <allowlist_csv> [base_url]` (seeds temporary spike allowlist and optional loopback endpoint in `AppContainer`), `spike-replace <target_text> <replacement_text>` (triggers a verified pre/post write on the active input session and records `EditOutcome`), and `spike-reset` (clears temporary spike overrides), returning `true` so `dump()` immediately outputs the updated delimited JSON diagnostics snapshot in one atomic ADB command.
    *   `src/release/.../DebugSpikeHook.kt` (shared by `beta` via `sourceSets`): Single-line no-op returning `false`.
*   **Rationale:** Makes Step 4's Physical-Device Gboard Feasibility Spike executable in one synchronous command while restricting access strictly to `adb shell` / `root` (`android.permission.DUMP`) so third-party apps on the test phone cannot inject spike commands.

##### 32. `app/src/main/kotlin/io/github/clementpoiret/ltandroid/LTAndroidApplication.kt`, `app/src/main/kotlin/io/github/clementpoiret/ltandroid/AppContainer.kt`, `app/src/main/kotlin/io/github/clementpoiret/ltandroid/diagnostics/ServiceDiagnosticsDumper.kt` (Create)
*   **Type / Scope:** Application root, manual DI container, and composition-root `dumpsys` serializer.
*   **Proposed Changes:**
    *   `LTAndroidApplication` & `AppContainer`: Instantiate `appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)` and all singletons (`SettingsStore`, `CredentialStore`, `BackendConfigRepository`, `LtLocalDatabase`, `LocalRepositories`, `InputPolicyEngine`, `DelegatingEditorBridgePort` forwarding to the live attached `AccessibilityInputBridge` or returning `null`/`CONNECTION_LOST` when detached, `TransportCircuitBreaker`, `LanguageToolClient`, stateless `CheckPipeline`, `VolatileTraceRingBuffer`, `SessionController`, `ServiceDiagnosticsDumper`). Hold `crashCircuitOpen: MutableStateFlow<Boolean>` initialized at startup via `SystemContextInspector` and resettable live from `DiagnosticsScreen`, plus live service/overlay diagnostics snapshot providers attached in `onServiceConnected()` and cleared in `onUnbind()`.
    *   `ServiceDiagnosticsDumper`: Serializes single-line PII-free JSON (`@Serializable` `DiagnosticsSnapshotDto` with `serviceBound`, `imeFlagActive`, `dormantProfile`, `backendType`, `sessionId`, `fsmState`, `lastGateVerdict`, `lastEditOutcome`, `pillRect`, `cardRect`, `volatileTextBuffersEmpty`, `lastProcessExitReason`, `recentTraces`) framed between `LTANDROID_DIAG_JSON_BEGIN` and `LTANDROID_DIAG_JSON_END` lines.
*   **Rationale:** Decouples application-scoped singletons from service-bound Android handles without leaking `AccessibilityService` instances and ensures deterministic `dumpsys` JSON extraction.

##### 33. `app/src/main/kotlin/io/github/clementpoiret/ltandroid/LTAndroidAccessibilityService.kt` (Create)
*   **Type / Scope:** Fixed-FQCN `AccessibilityService` entry point.
*   **Proposed Changes:**
    *   In `onServiceConnected()`, attach `AccessibilityInputBridge` to `AppContainer.delegatingEditorBridgePort`, register live service/overlay diagnostics providers, register `ACTION_SCREEN_OFF` with `Context.RECEIVER_NOT_EXPORTED` and `ConnectivityManager.NetworkCallback` (resetting `TransportCircuitBreaker`), and sync `PauseQuickSettingsTileService` via `TileService.requestListeningState()`.
    *   Delegate `onCreateInputMethod` to `AccessibilityInputBridge`; read initial `TYPE_INPUT_METHOD` bounds synchronously via `getWindows()` when attaching an allowlisted session on `onStartInput`.
    *   Reactively observe `BackendConfigPort.observeBackendReady()`, `SettingsPort.observeRuntimeSettings()`, `AppPolicyPort.observePolicies()`, and `AppContainer.crashCircuitOpen` to switch `setServiceInfo()` between Dormant Profile (`eventTypes = 0`, `packageNames = arrayOf(packageName)`, IME flags cleared) and Active Profile (`packageNames = null`, IME flags set, enabling `TYPE_WINDOWS_CHANGED` only while a session is attached).
    *   Attach/detach `OverlayHost` from `SessionController.uiState` (Step 5); in `onUnbind()`/`onDestroy()`, detach the bridge/diagnostics providers and idempotently unregister the `ACTION_SCREEN_OFF` receiver and `NetworkCallback` guarded by boolean registration flags.
    *   In `dump(fd, writer, args)`, verify `android.permission.DUMP` / `SHELL_UID` / `ROOT_UID` / `myUid()`, invoke `DebugSpikeHook.handleIfDebug(...)` when args are present, and emit framed JSON via `ServiceDiagnosticsDumper`.
*   **Rationale:** Keeps the component FQCN fixed across upgrades while managing service-bound listeners, profile switching, and secure diagnostics cleanly.

##### 34. `app/src/main/kotlin/io/github/clementpoiret/ltandroid/overlay/OverlayHost.kt`, `app/src/main/kotlin/io/github/clementpoiret/ltandroid/overlay/OverlayLifecycleOwner.kt`, `app/src/main/kotlin/io/github/clementpoiret/ltandroid/overlay/FloatingPillOverlay.kt`, `app/src/main/kotlin/io/github/clementpoiret/ltandroid/overlay/CorrectionCardContent.kt` (Create)
*   **Type / Scope:** Disposable non-focusable Material Design 3 overlay surface.
*   **Proposed Changes:**
    *   `OverlayHost` & `OverlayLifecycleOwner`: Obtain `WindowManager` strictly from the `AccessibilityService` context. On `Hidden -> Visible`, allocate a fresh `OverlayViewHolder` containing a new `OverlayLifecycleOwner` (`performAttach()` and `performRestore(null)` before `ON_CREATE`/`ON_START`/`ON_RESUME`), a lightweight `FrameLayout` root overriding `dispatchTouchEvent`/`onTouchEvent` to intercept `MotionEvent.ACTION_OUTSIDE` and collapse expanded cards, and a `ComposeView` using `ViewCompositionStrategy.DisposeOnDetachedFromWindow` (zero `rememberSaveable` on text/matches). Attach with `TYPE_ACCESSIBILITY_OVERLAY`, immutable flags `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_WATCH_OUTSIDE_TOUCH | FLAG_SECURE`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `Gravity.TOP or Gravity.START`, `PixelFormat.TRANSLUCENT`, and `WRAP_CONTENT` bounds. Reuse the active `OverlayViewHolder` across visible state updates via `StateFlow` and `updateViewLayout` for flicker-free rendering; on `Visible -> Hidden`/`IDLE`, move lifecycle to `ON_DESTROY`, call `WindowManager.removeViewImmediate()`, and null the holder.
    *   `FloatingPillOverlay`: Hidden on empty fields, below `minAutoCheckChars`, and on automatic zero-match checks; displays a 1.5-second `AllClear` badge after manual zero-match checks or final fixes; enforces `48.dp` minimum touch targets (`minimumInteractiveComponentSize()`) with TalkBack `contentDescription` and polite live-region semantics; docks left/right above `TYPE_INPUT_METHOD` bounds clamped against `WindowManager.currentWindowMetrics` and `WindowInsets.Type.statusBars() or displayCutout() or navigationBars()`; disambiguates tap vs. vertical drag (`> 12.dp`, persisted normalized coordinates) vs. horizontal swipe-dismiss (`> 48.dp`, transitioning to `EXCLUDED`).
    *   `CorrectionCardContent`: Shared stateless Material Design 3 card prohibiting Material Design 3 sub-window popups (`DropdownMenu`, `ModalBottomSheet`, `TooltipBox`); renders surrogate-safe contextual snippets, Tier A replacement chips or Tier B 1-tap copy chips, `Undo`, pre-edit mismatch copy recovery, `Ignore once`, `Add to dictionary`, `Disable rule`, inline language chips (`"Auto"` + up to 4 configured/per-app languages), optional `"Replace"` / `"Copy corrected text"` button for Tier C, and `Close`.
*   **Rationale:** Prevents `BadTokenException`, `LifecycleRegistry` reuse crashes, Android 15 cutout deprecations, overlay flicker, and missed pass-through taps.

##### 35. `app/src/main/kotlin/io/github/clementpoiret/ltandroid/processtext/ProcessTextActivity.kt` and `app/src/main/kotlin/io/github/clementpoiret/ltandroid/tile/PauseQuickSettingsTileService.kt` (Create)
*   **Type / Scope:** Tier C selection companion and Quick Settings pause tile.
*   **Proposed Changes:**
    *   `ProcessTextActivity`: Sets `FLAG_SECURE`, extracts input via `intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()`, finishes `RESULT_CANCELED` on null/blank input, shows a setup prompt when the backend is unconfigured or credentials are corrupted, invokes stateless `CheckPipeline` (independent of singleton `SessionController`), maintains local `draftText` with chip application + `MatchVerifier.shiftRemainingMatches` + 1-step local undo + inline language re-check chips, displays a `"No issues found"` state (`"Done"` returning `RESULT_CANCELED` when `draftText == initialText`), enables `"Replace"` when `draftText != initialText` returning `setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, draftText))` (or copies `draftText` via `ClipboardManager` when `Intent.EXTRA_PROCESS_TEXT_READONLY == true`), and releases references on finish.
    *   `PauseQuickSettingsTileService`: Single-tap dispatches `SettingsPort.setGloballyPaused(!current)` on `AppContainer.appScope` and updates `Tile.state` (`STATE_ACTIVE` / subtitle `"Active"` when ready, bound, and `!globallyPaused`; `STATE_INACTIVE` / subtitle `"Paused"` when `globallyPaused`; `STATE_UNAVAILABLE` with `"Setup required"`, `"Service off"`, or `"Crash guard"` otherwise), triggering Dormant/Active service profile updates.
*   **Rationale:** Handles `SpannableString` host selections reliably, avoids no-op host undo entries, and keeps Quick Settings pause state synced without polling.

##### 36. `app/src/main/kotlin/io/github/clementpoiret/ltandroid/ui/MainActivity.kt`, `OnboardingScreen.kt`, `BackendSettingsScreen.kt`, `AppAllowlistScreen.kt`, `CheckingSettingsScreen.kt`, `DictionaryScreen.kt`, `DiagnosticsScreen.kt`, `Theme.kt` (Create)
*   **Type / Scope:** Material Design 3 configuration, onboarding, and diagnostics UI (`app/src/main/kotlin/io/github/clementpoiret/ltandroid/ui/`).
*   **Proposed Changes:**
    *   `Theme.kt`: Defines `LTAndroidTheme` using Material Design 3 dynamic color (`dynamicDarkColorScheme`/`dynamicLightColorScheme` on Android 13+) with static light/dark fallback color schemes and typography.
    *   `MainActivity`: Presents full-screen first-run `OnboardingScreen` (hiding the bottom bar until configured, with a `"Skip to Settings / Import Backup"` action) outside a 5-tab Material Design 3 `NavigationBar` (`Backend`, `Apps`, `Checking`, `Dictionary`, `Diagnostics`). Handles `TileService.ACTION_QS_TILE_PREFERENCES` in both `onCreate` and `onNewIntent` (routing to `Onboarding` when `Unconfigured`, else `Diagnostics`), and applies `FLAG_SECURE` dynamically on `Onboarding`/`Backend` credential routes.
    *   `OnboardingScreen` & `BackendSettingsScreen`: First-run Premium vs. Self-Hosted setup calling atomic `BackendConfigPort.updateBackend(...)` (in-app `http://` Tailscale/WireGuard warning, optional proxy auth), single-request "Test Connection" button, Android 13 vs. 14/15 two-pass Restricted Settings wizard with direct intent buttons (`ACTION_ACCESSIBILITY_SETTINGS`, `ACTION_APPLICATION_DETAILS_SETTINGS`), and battery check (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`).
    *   `AppAllowlistScreen`: Opt-in launcher app list (no "Select All"), per-app controls (`forceReadOnly`, `defaultLanguage`, `casualChatPreset`), and badges on excluded `AutofillService`, `CredentialProviderService`, and IME packages.
    *   `CheckingSettingsScreen`: Controls for `LanguageConfig` (`language`, `preferredVariants`, `motherTongue`), `CheckMode` (`AUTO`/`MANUAL`), delimiter/composing debounce delays, and `minAutoCheckChars`.
    *   `DictionaryScreen`: Searchable SQLite personal dictionary and disabled-rules manager (add/remove words, re-enable rules) plus JSON backup export/import excluding credentials (`CreateDocument`/`OpenDocument`).
    *   `DiagnosticsScreen`: Live service/Dormant status, 1-tap **"Open System Accessibility Settings"** button, `"Re-run Setup Wizard"` action, crash-circuit reset banner (persisting `crashCircuitAcknowledgedAt = System.currentTimeMillis()` and flipping `AppContainer.crashCircuitOpen` to `false`), last process exit reason, last gate verdict (explaining Signal Incognito Keyboard pauses), redacted trace preview, and `Intent.ACTION_SEND` (`text/plain`) redacted export.
*   **Rationale:** Keeps navigation within Material Design 3's 5-destination bound while surfacing onboarding, credential security, per-app controls, and redacted diagnostics clearly.

##### 37. `app/src/test/kotlin/io/github/clementpoiret/ltandroid/diagnostics/ServiceDiagnosticsDumperTest.kt`, `app/src/androidTest/kotlin/io/github/clementpoiret/ltandroid/EndToEndOverlayTest.kt`, `app/src/androidTest/kotlin/io/github/clementpoiret/ltandroid/ProcessTextActivityTest.kt` (Create)
*   **Type / Scope:** JUnit 4 JVM redaction test (`:app:testDebugUnitTest`) and emulator instrumentation tests (`:app:connectedDebugAndroidTest`).
*   **Proposed Changes:**
    *   `ServiceDiagnosticsDumperTest` (JVM unit test): Verifies `LTANDROID_DIAG_JSON_BEGIN`/`LTANDROID_DIAG_JSON_END` framing, `DiagnosticsSnapshotDto` JSON schema, and absence of canary draft text, API keys, usernames, and denied package names.
    *   `EndToEndOverlayTest` (emulator test): Configures `LTAndroidApplication.container` directly against `MockWebServer`'s `http://127.0.0.1:<port>` with `BackendCredentials.None` and allowlists `io.github.clementpoiret.ltandroid.testharness` (resetting stores in `@After` and extracting delimited `dumpsys` JSON to confirm `dormantProfile == false`). Drives `:test-harness` (`EditText`, `NoOffsetEditText`, Compose `BasicTextField`, `WebView`) via UI Automator asserting allowlisted checks, denied verdicts, `APPLIED_VERIFIED` without keyboard focus loss, Tier B fallback on `NoOffsetEditText`, empty-field pill hiding, `pillRect` above IME bounds, and `volatileTextBuffersEmpty == true` on field exit.
    *   `ProcessTextActivityTest` (emulator test): Tests editable (`SpannableString`), read-only, zero-match (`RESULT_CANCELED`), blank, unconfigured, and >60,000-code-unit `ACTION_PROCESS_TEXT` flows against `MockWebServer` while the accessibility service is paused.
*   **Rationale:** Verifies diagnostics redaction on the JVM and exercises overlay focus preservation, Tier B fallback, and Tier C flows end-to-end on the Android 15 emulator.

---

#### Module 7: `:test-harness` (Standalone Android Test APK)

##### 38. `test-harness/build.gradle.kts`, `test-harness/src/main/AndroidManifest.xml`, `test-harness/src/main/kotlin/io/github/clementpoiret/ltandroid/testharness/HarnessActivity.kt`, `test-harness/src/main/kotlin/io/github/clementpoiret/ltandroid/testharness/NoOffsetEditText.kt`, `test-harness/src/main/assets/editor_harness.html` (Create)
*   **Type / Scope:** Standalone Android test target (`com.android.application`, `kotlin("android")`, `kotlin("plugin.compose")`; `applicationId` and `namespace = "io.github.clementpoiret.ltandroid.testharness"`; excluded from release artifacts).
*   **Proposed Changes:**
    *   `test-harness/build.gradle.kts` & `AndroidManifest.xml`: Configure `minSdk = 33`, `targetSdk = 35`, `compileSdk = 35`, `buildFeatures { compose = true }`, Compose BOM (`ui`, `material3`, `activity-compose`), and platform theme `android:Theme.Material.Light.NoActionBar`.
    *   `HarnessActivity.kt`, `NoOffsetEditText.kt`, `editor_harness.html`: Single-screen Activity with tabs covering: (1) native `EditText` (normal, password, numeric, `IME_FLAG_NO_PERSONALIZED_LEARNING`), (2) `NoOffsetEditText` (overriding `onCreateInputConnection` to wrap `super.onCreateInputConnection(outAttrs)` in an `InputConnectionWrapper` whose `getSurroundingText(...)` returns `SurroundingText(base.text, base.selectionStart, base.selectionEnd, -1)`), (3) Jetpack Compose `BasicTextField`, and (4) `WebView` loading `file:///android_asset/editor_harness.html` (`<textarea>`, `<input type="password">`, `<div contenteditable="true">` with simulated `@mention` spans and emojis).
*   **Rationale:** Exercises native, Compose, WebView, and Tier B (`offset == -1`) fallback paths in emulator tests without external third-party apps, accounts, or cross-platform frameworks.

### Verification Plan

*   **Compilation & Build:**
    *   `./gradlew :app:assembleDebug :app:assembleBeta :test-harness:assembleDebug`
    *   `./gradlew :app:assembleRelease` (verified with ephemeral test keystore env vars `LT_KEYSTORE_PATH`, `LT_KEYSTORE_PASSWORD`, `LT_KEY_ALIAS`, `LT_KEY_PASSWORD` to validate R8 shrinking/keep rules).
*   **Unit Tests & Branch Coverage (Required Local Gate):**
    *   `./gradlew :policy-engine:test :session-core:test :lt-transport:test :editor-bridge:testDebugUnitTest :app:testDebugUnitTest`
    *   `./gradlew :policy-engine:koverVerify :session-core:koverVerify :lt-transport:koverVerify` (enforcing `>= 90%` `CoverageUnit.BRANCH` coverage via Kover).
*   **Static Analysis, Linting & Privacy Guard:**
    *   `./gradlew ktlintCheck lintDebug && ./scripts/verify-privacy-invariants.sh`
*   **Instrumented Storage & Emulator E2E Tests:**
    *   `scripts/run-emulator-tests.sh` (boots `ltandroid-api35` headless, enables soft keyboard display, installs `:app` + `:test-harness`, enables accessibility post-install, and runs `:storage-local:connectedDebugAndroidTest` and `:app:connectedDebugAndroidTest`).
*   **Physical-Device ADB Release Smoke Matrix (User-Assisted with Gboard):**
    *   Follow Step 6's release checklist in `docs/testing/emulator_and_adb_setup.md` alongside `scripts/run-adb-smoke.sh status` on a physical Android 13+ test device with Gboard active across Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome, and Obsidian, verifying:
        *   (a) Single-IPC `commitText` on an actively composing trailing word and selection-confirmed `setSelection` + `commitText` on non-composing words.
        *   (b) Emoji surrogate pairs and `@mentions` preceding typos.
        *   (c) Cursor-window boundary trimming on a draft exceeding 5,000 characters.
        *   (d) Signal Incognito Keyboard exclusion verdict and Android 14+ `accessibilityDataSensitive="yes"` check.
        *   (e) Quick Settings Dormant toggle, subtitle transitions, long-press to `MainActivity` Diagnostics, and `ACTION_PROCESS_TEXT` fallback.
        *   (f) Simulated `429`, `401`, and unreachable-LAN exponential-backoff recovery via `adb reverse` local mock server.

--------------------------------------------------------------------------------

<!-- Provenance: Indicates initial structural drafting via Elephant-Goldfish Model (EGM). -->

*Drafted with Elephant-Goldfish Model (EGM)*
