# Build and scripts

## Toolchain

| Component | Version | Set in |
| :-- | :-- | :-- |
| JDK | 25 | `jvmToolchain(25)` in each module |
| Gradle | 9.9.4, through the wrapper | `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle plugin | 9.5.3 | `gradle/libs.versions.toml` |
| Kotlin | 2.5.0 | `gradle/libs.versions.toml` |
| Android SDK platform | 37.2 | `compileSdk` in each Android module |
| Android build tools | 37.0.0 | `buildToolsVersion` in each Android module |
| Lowest Android version | 13 (API level 33) | `minSdk` in each Android module |
| ktlint | 2.0.0 | `build.gradle.kts` |

`gradle/libs.versions.toml` lists the versions of all libraries. `settings.gradle.kts` has no toolchain resolver, so
Gradle uses an installed JDK 25 and does not download one.

## Modules

| Module | Kind | Depends on | Contains |
| :-- | :-- | :-- | :-- |
| `:policy-engine` | JVM library | nothing | The rules that decide whether a field may be read |
| `:session-core` | JVM library | `:policy-engine` | The session, the checking pipeline and the port interfaces |
| `:lt-transport` | JVM library | `:session-core` | The LanguageTool client, the circuit breaker, address rules |
| `:storage-local` | Android library | `:policy-engine`, `:session-core` | Credentials, settings, dictionary, backup |
| `:editor-bridge` | Android library | `:policy-engine`, `:session-core` | Reading, writing and inspecting fields |
| `:app` | Android app | all of the above | Service, overlay, text-selection page, tile, settings pages |
| `:test-harness` | Android app | nothing | Text fields for the end-to-end tests |

[Architecture](../explanation/architecture.md) explains the reasons for this split.

## Gradle tasks

| Task | Does |
| :-- | :-- |
| `:app:assembleDebug`, `:app:assembleBeta`, `:app:assembleRelease` | Builds the APK of that build type |
| `:app:installDebug` | Builds the debug APK and installs it |
| `:policy-engine:test`, `:session-core:test`, `:lt-transport:test` | Runs the unit tests of a JVM module |
| `:editor-bridge:testDebugUnitTest`, `:app:testDebugUnitTest` | Runs the unit tests of an Android module |
| `koverVerify` in the three JVM modules, such as `:session-core:koverVerify` | Fails below 90 % branch coverage |
| `ktlintCheck` | Fails on code style problems |
| `ktlintFormat` | Corrects code style problems |
| `lintDebug` | Runs Android lint |
| `:storage-local:connectedDebugAndroidTest` | Runs the storage tests on a device |
| `:app:connectedDebugAndroidTest` | Runs the end-to-end tests on a device |

Generated serializers do not count towards the coverage. `.editorconfig` holds the style settings. `app/lint.xml` holds
the lint exceptions.

`gradle.properties` gives Gradle a heap of 2 GB and turns on the build cache and parallel builds.

## Build types

| Build type | Application id | Minified | Signed with |
| :-- | :-- | :-- | :-- |
| `debug` | `io.github.clementpoiret.ltandroid.debug` | no | the debug key |
| `beta` | `io.github.clementpoiret.ltandroid.beta` | yes | the release key if it is set, otherwise the debug key |
| `release` | `io.github.clementpoiret.ltandroid` | yes | the release key if it is set, otherwise unsigned |

Minified builds use R8 and remove unused resources. The three application ids differ, so all three builds can be
installed side by side.

`versionCode` and `versionName` are in `app/build.gradle.kts`.

## Output paths

All modules write to `.cache/build/<module>/` in the checkout, not to `<module>/build/`.

| Output | Path below `.cache/build/` |
| :-- | :-- |
| Debug APK | `app/outputs/apk/debug/app-debug.apk` |
| Beta APK | `app/outputs/apk/beta/app-beta.apk` |
| Release APK | `app/outputs/apk/release/app-release.apk` |
| Release APK without a key | `app/outputs/apk/release/app-release-unsigned.apk` |
| Reports of tests, coverage and lint | `<module>/reports/` |

## Environment variables

| Variable | Read by | Meaning |
| :-- | :-- | :-- |
| `LT_KEYSTORE_PATH` | `app/build.gradle.kts` | The release keystore. A relative path starts at `app/`. |
| `LT_KEYSTORE_PASSWORD` | `app/build.gradle.kts` | Password of the keystore |
| `LT_KEY_ALIAS` | `app/build.gradle.kts` | Name of the key in the keystore |
| `LT_KEY_PASSWORD` | `app/build.gradle.kts` | Password of the key |
| `ANDROID_HOME` | Gradle, scripts | The Android SDK. Must be writable for `bootstrap-android-sdk.sh`. |
| `ANDROID_AVD_HOME` | Android tools, `bootstrap-android-sdk.sh` | Folder of the emulators. Default: `~/.android/avd`. |
| `ANDROID_SERIAL` | adb, Gradle | The device to use when several are attached |
| `TMPDIR` | `run-emulator-tests.sh` | Folder of the emulator log. Default: `/tmp`. |

`LT_KEYSTORE_PATH` alone decides whether the build configures release signing. The other three `LT_` variables are read
only if it is set. `run-emulator-tests.sh` sets `ANDROID_SERIAL` itself and ignores an existing value.

## Scripts

All scripts need Bash 4 or newer. macOS comes with Bash 3.2, so install a newer one there.

### `scripts/bootstrap-android-sdk.sh`

Installs the Android SDK into `$ANDROID_HOME`. It can run again at any time.

- **Needs:** `sdkmanager` and `avdmanager` on the `PATH`, and `ANDROID_HOME`.
- **Accepts** the Android SDK licences on behalf of the user.
- **Installs** `platforms;android-37.2`, `build-tools;37.0.0`, `platform-tools`, `emulator` and
  `system-images;android-35;google_apis;x86_64`.
- **Creates** the emulator `ltandroid-api35`, a Pixel 7, unless it exists.

### `scripts/run-emulator-tests.sh`

Runs the instrumented tests of `:storage-local` and `:app`.

- **Needs:** `adb` on the `PATH`, and either an attached emulator or `emulator` and `ltandroid-api35`.
- **Device:** the first attached emulator. Without one, it starts `ltandroid-api35` without a window on port 5554 and
  waits up to 300 seconds. It never uses a phone.
- **Changes on the device:** shows the on-screen keyboard although a hardware keyboard is attached, hides crash and "not
  responding" dialogs, installs the debug app and the test harness, and turns on the accessibility service of the debug
  app.
- **Afterwards:** stops the emulator that it started. An emulator that was already attached keeps running and gets its
  Android settings back. Gradle uninstalls the debug app, which deletes its settings and sign-in details.
- **Log of the emulator:** `ltandroid-api35.log` in `$TMPDIR`.

### `scripts/run-adb-smoke.sh`

Controls the debug build on an attached device. It needs `adb` and `jq`.

| Command | Does |
| :-- | :-- |
| `install` | Builds and installs the debug APK |
| `configure <apps> [address]` | Replaces the allowed apps and the server until `reset` or until the app stops |
| `replace <text> <replacement>` | Replaces the last occurrence of the text in the open field, and verifies the result |
| `reset` | Ends the replacement of `configure` |
| `status` | Changes nothing |

- `<apps>` is a list of package names, separated by commas.
- `[address]` must be `http://` or `https://` with the host `127.0.0.1` or `localhost`. Without an address no server is
  set up, and no text is sent.
- `replace` works in a field that is open in an allowed app. It records its result only after `configure`.
- `replace` waits 1.5 seconds for its result. After that it records `CONNECTION_LOST`, although the text may have
  changed.
- Every command except `install` prints `fsmState`, `lastGateVerdict`, `lastEditOutcome`, `volatileTextBuffersEmpty`,
  `dormantProfile` and `imeFlagActive`. [Diagnostics output](diagnostics-output.md) defines them.

### `scripts/verify-privacy-invariants.sh`

Fails if the source would weaken the privacy of the app. It needs `python3`. It reports:

- `android.util.Log`, `HttpLoggingInterceptor` or `QUERY_ALL_PACKAGES` in the main sources
- KSP or the `logging-interceptor` library in the build
- `allowBackup` that is not `false` in the manifest
- `isAccessibilityTool` that is not `false` in the configuration of the accessibility service
- a network rule for `api.languagetoolplus.com` that allows unencrypted traffic, trusts certificate authorities other
  than those of the system, or leaves out subdomains

### `scripts/check-release-tag.sh`

Fails unless the current commit can be released under the given tag, for example `v0.2.0`. It needs Git, the earlier
tags and `origin/main`. It checks that:

- the tag has the form `vX.Y.Z` and matches `versionName`
- the commit is on `origin/main`
- `versionCode` is higher than in every earlier release tag

## Development shell

`devenv.nix` provides Git, JDK 25, Gradle, jq, OpenBSD netcat and Python 3, and these commands:

| Command | Does |
| :-- | :-- |
| `sdkmanager` | Runs Google's tool from the Nix store. It needs `--sdk_root="$ANDROID_HOME"`. |
| `avdmanager` | Runs Google's tool from the Nix store on the SDK in `$ANDROID_HOME` |
| `adb`, `emulator` | Runs the binary in `$ANDROID_HOME` inside `android-fhs` |
| `android-fhs` | Opens a shell with the folder layout that Google's binaries expect |

It sets these variables:

| Variable | Value |
| :-- | :-- |
| `ANDROID_HOME` | `~/.local/share/android-sdk` |
| `ANDROID_AVD_HOME` | `~/.local/share/android-avd` |
| `GRADLE_USER_HOME` | `~/.cache/gradle` |
| `JAVA_HOME` | JDK 25 from the Nix store |
| `GRADLE_OPTS` | Makes the build use `aapt2` from the Nix store |

## Test suites

### On the computer

| Module | Suite | Protects |
| :-- | :-- | :-- |
| `:policy-engine` | `InputPolicyEngineTest` | The order of the rules, and that unknown field kinds are denied |
| `:session-core` | `SessionControllerTest` | Unread denied fields, text released on every exit, edits, throttling |
| `:session-core` | `CheckPipelineTest` | How a request is built and an answer is checked |
| `:session-core` | `WindowTrimmerTest` | Where the text around the cursor is cut |
| `:session-core` | `LanguageResolverTest` | Which language is used |
| `:session-core` | `MarkupMaskerTest` | Markup is marked without losing a character |
| `:session-core` | `MatchPostProcessorTest` | Dictionary words, disabled rules and ignored issues are hidden |
| `:session-core` | `MatchVerifierTest` | Positions are checked before a write and moved after it |
| `:session-core` | `WordNormalizerTest` | How words are compared with the dictionary |
| `:session-core` | `VolatileTraceRingBufferTest` | The limit of the event list, and apps that stay unnamed |
| `:lt-transport` | `LanguageToolClientTest` | Request format, sign-in, redirects, limits, cancelling |
| `:lt-transport` | `TransportCircuitBreakerTest` | The pauses after failures |
| `:lt-transport` | `UrlNormalizerTest` | Which server addresses are accepted |
| `:editor-bridge` | `AccessibilityInputBridgeTest` | Positions, verified writes, slow editors, undo |
| `:editor-bridge` | `SystemContextInspectorTest` | Field kinds, sensitive fields, protected apps, crash detection |
| `:app` | `ServiceDiagnosticsDumperTest` | The format of the diagnostics output, and what it leaves out |
| `:app` | `DelegatingEditorBridgePortTest` | Repeated reads while an app is busy |

### On an emulator

| Module | Suite | Protects |
| :-- | :-- | :-- |
| `:storage-local` | `CredentialStoreTest` | Encryption, damaged storage, credentials bound to one server |
| `:storage-local` | `SettingsStoreTest` | Settings, also when their file cannot be read or written |
| `:storage-local` | `SettingsBackupCodecTest` | Export, import and restoring the old state after a failed import |
| `:storage-local` | `LtLocalDatabaseTest` | Dictionary, app options and disabled rules |
| `:app` | `AppContainerTest` | Whether the service learns that it may check, after quick changes of the settings |
| `:app` | `EndToEndOverlayTest` | The enabled service in the test harness, with a fake LanguageTool server |
| `:app` | `ProcessTextActivityTest` | The text-selection page while checking is paused |

`EndToEndOverlayTest` needs Gboard and the test harness. It replaces the settings of the debug app while it runs.
Afterwards Gradle uninstalls the debug app together with its settings. Its tests for data-sensitive fields run on
Android 14 or newer only.

## Test harness

`:test-harness` installs as "LTAndroid test harness", with the application id
`io.github.clementpoiret.ltandroid.testharness`. It has one tab for each kind of editor. Install it with
`./gradlew :test-harness:installDebug`, and allow it on the **Apps** page like any other app.

| Tab | Fields |
| :-- | :-- |
| `NATIVE` | Text, password, number, incognito, and on Android 14 or newer a data-sensitive field |
| `NO_OFFSET` | A text field that reports neither the position of its text nor the cursor |
| `COMPOSE` | A Compose text field, and on Android 14 or newer a data-sensitive one |
| `WEB` | A web page with a text area, a password field and a rich-text editor that contains a mention |

The string extra `tab` selects a tab at the start. With `--ez focused true` the text field of the `COMPOSE` tab has the
focus from the start:

```sh
adb shell am start -n io.github.clementpoiret.ltandroid.testharness/.HarnessActivity --es tab WEB
```
