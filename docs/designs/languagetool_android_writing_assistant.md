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
10. `isNodeSensitive()` (evaluated lazily via `findFocus(FOCUS_INPUT)`; Android 14+ hides `accessibilityDataSensitive="yes"` views from the service instead of flagging them. For a hidden Compose field, Android answers with a node that does not have the focus, as it also does for a visible one that was focused from the start. Outside web pages, the focused node is therefore searched for near a reported node without focus. A focused node that is still not found after a brief retry counts as sensitive) -> `DENIED_NODE_SENSITIVE`; otherwise `ALLOWED`.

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
    *   `MarkupMasker` tokenizes spans in strict precedence (fenced code blocks > inline backtick code > Markdown links `[label](url)` keeping `label` as `text` > URLs > `@mentions`/`#channels` > `\uFFFC` > runs of line breaks) into `AnnotationSegment`s whose concatenated `text` + `markup` strings equal `trimmedText` verbatim, with `interpretAs = " "` for fenced blocks/`\uFFFC`, `"Alice"`/`"word"` placeholders for mentions/inline code/URLs, and `"\n\n"` for line breaks: after a single one, LanguageTool Premium's AI rules often suggest the first word of the line twice. LanguageTool's `AnnotatedText` maps returned `offset`/`length` natively into raw UTF-16 coordinates; `CheckPipeline` validates returned `offset`/`length` bounds and surrogate boundaries, drops any malformed match, cuts off line breaks at the end of a match and of its replacements (the AI rules count them as part of the word before), and then drops any match that is empty or overlaps a `markup` span (so no correction removes a line break).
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
*   **Compose Lifecycle & Sub-Window Prohibition:** `OverlayLifecycleOwner` calls `savedStateRegistryController.performAttach()` and `performRestore(null)` before `ON_CREATE`/`ON_START`/`ON_RESUME` and binds to `ComposeView` with `ViewCompositionStrategy.DisposeOnDetachedFromWindow` (zero manual `Recomposer`, zero `rememberSaveable` on text/matches). `OverlayHost` reuses one live `OverlayViewHolder` across visible state transitions (`Checking -> Ready -> AllClear`) via `StateFlow` and `updateViewLayout` for flicker-free rendering; on `Visible -> Hidden`/`IDLE`, it moves lifecycle to `ON_DESTROY`, calls `WindowManager.removeViewImmediate()`, and nulls the holder, allocating a fresh `OverlayViewHolder` on the next `Hidden -> Visible` transition. The system may show the last picture of the pill (an icon with a count or a fixed label, never typed text) for up to 100 ms while it fades out. The card never fades out: it leaves the screen with the text. Material Design 3 sub-window popups (`DropdownMenu`, `ModalBottomSheet`, `TooltipBox`) are prohibited inside `TYPE_ACCESSIBILITY_OVERLAY`; inline chips handle language switching (`"Auto"` + up to 4 configured/per-app languages).
*   **Empty-Field, Zero-Match, Touch Ergonomics & Drag/Swipe UX:** The pill stays hidden on empty fields, below `minAutoCheckChars`, and when an automatic check returns 0 matches (with no active `UndoSnapshot`). While no pill is visible, the checking state appears only once a check takes longer than 500 ms. A short vibration confirms each correction made in place. Interactive controls enforce `48.dp` minimum touch targets (`minimumInteractiveComponentSize()`) with TalkBack `contentDescription` and polite live-region semantics so taps do not miss into the underlying app. After an explicit manual check with 0 matches or after applying the final card fix, the pill shows a 1.5-second `AllClear` checkmark badge (staying open while `Undo` is active) before auto-hiding. Vertical drag (`> 12.dp`) persists normalized edge coordinates; horizontal swipe (`> 48.dp`) transitions to `Excluded`, cancelling in-flight calls and releasing buffers until next `onStartInput`. IME bounds read synchronously via `getWindows()` on `onStartInput` and update via session-scoped `TYPE_WINDOWS_CHANGED`, clamped against `WindowManager.currentWindowMetrics` and `WindowInsets` (`statusBars`, `displayCutout`, `navigationBars`).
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

*   **Question 1 — Empirical Gboard Spike App Availability & Go/No-Go Threshold (answered on 2026-12-28: Go):** Tier A (verified in-place replacement) stays the primary IME-session flow. With Gboard active on a physical phone, verified writes passed in all 12 apps tried: Signal, WhatsApp, Mattermost, Messenger, Instagram, Reddit, Proton Mail, Obsidian, Logseq, Claude, Brave, and the web version of Messenger in Hermit. Discord, Google Messages, and Chrome were not tested. The criterion was to pivot the primary UX to Tier B (read-only card + 1-tap copy) plus Tier C (`ACTION_PROCESS_TEXT`) if major messaging apps failed verified writes.

## Future Improvements

*   **On-Device Constrained Language Pre-Classifier:** Bundle compact open-source n-gram profiles constrained to the user's 2–4 active languages to raise short-message bilingual accuracy without server round-trips.
*   **Expanded `MarkupMasker` Syntax Profiles:** Support specialized formats (LaTeX, Org-mode, Jira/Slack syntax) based on user feedback.
*   **Standalone Open-Source Keyboard Integration:** Reuse pure-JVM `:lt-transport` and `:session-core` modules in a separate contribution to an open-source Android IME (HeliBoard, FlorisBoard, or FUTO Keyboard) if keyboard-native integration is pursued later.
