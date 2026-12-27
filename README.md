# LTAndroid

LTAndroid brings [LanguageTool](https://languagetool.org) grammar and spelling checks to the Android apps you already
write in, without replacing your keyboard. It targets Android 13 and newer and is distributed as a sideloaded,
open-source APK.

It has two entry points that share one client, one privacy policy and one interface:

- **Accessibility service.** Reads the text around the cursor in apps you explicitly allow, shows a small floating
  pill with the number of issues, and opens a correction card that never takes focus away from the keyboard.
  Replacements are verified before and after writing. Editors that do not support verified writes get a one-tap copy
  button instead.
- **Text-selection action.** Select text and choose *Check with LanguageTool*. This works even while the accessibility
  service is paused or disabled. Android hides installed apps from each other, so the entry is missing in apps that do
  not declare that they look for text-selection actions.

## What you need

LTAndroid has no built-in server. You bring one of:

- **LanguageTool Premium:** your account e-mail and an API key.
- **A self-hosted LanguageTool server:** its base URL, for example `https://lt.example.org` or
  `https://host.example.org/languagetool`, with optional Basic, Bearer or custom-header authentication.

LTAndroid never falls back from one to the other, and never uses the free public LanguageTool endpoint.

### Self-hosted servers and `http://`

Android's system and user-installed certificate authorities are both trusted for self-hosted servers. Plain `http://`
URLs work, but your text and any authentication header then travel unencrypted. A home address such as
`http://192.168.1.10:8081` can also resolve to a stranger's machine on another Wi-Fi network that uses the same address
range. Prefer HTTPS, or reach the server through Tailscale or WireGuard.

## Privacy

- Nothing is read or sent until you configure a backend **and** allow at least one app. Newly installed apps are never
  allowed automatically.
- Password, number, phone, date, URL and e-mail fields, incognito fields, password managers, keyboards and fields that
  Android marks as sensitive are always skipped. This cannot be overridden. Signal's *Incognito Keyboard* setting marks
  its fields as incognito, so use the text-selection action there.
- Android hides some sensitive fields from accessibility services, so a field that LTAndroid cannot see counts as
  sensitive. This also skips the few editors that lack accessibility support.
- Text goes only to the server you configured. There is no telemetry, analytics or crash reporting.
- Credentials are encrypted with a key held in the Android Keystore and are excluded from backups and exports.

**Limits of in-memory retention.** Typed text and results are held in memory only, never written to storage. When you
leave the field, turn the screen off, dismiss the pill or stop typing for 60 seconds, LTAndroid drops every reference to
them. Java and Kotlin strings are immutable, so they cannot be overwritten: the memory is reclaimed when Android's
garbage collector next runs, not at the instant you leave the field.

## Installing

1. Install the APK and **open LTAndroid once**. Android only offers the restricted-settings unlock for apps that have
   been started.
2. Follow the setup screen to configure and test your backend, and allow the apps you write in.
3. Enable the accessibility service. Android restricts this for sideloaded apps, so it takes two passes:

   **Android 13**
   1. Open *Settings → Accessibility → LTAndroid writing assistant* and try to turn it on. Android shows a
      *Restricted setting* message. This attempt is required, because it makes the next option appear.
   2. Open *Settings → Apps → LTAndroid*, tap ⋮ and choose *Allow restricted settings*.
   3. Return to the accessibility page and turn the service on.

   **Android 14 and 15**
   1. Try to turn the service on as above and dismiss the *Restricted setting* message.
   2. Open *Settings → Apps → LTAndroid*, tap ⋮, choose *Allow restricted settings* and confirm with your PIN or
      fingerprint.
   3. Return to the accessibility page and turn the service on.

4. If your phone stops background apps aggressively, exempt LTAndroid from battery optimisation. The setup screen links
   to the right page.
5. Optionally add the *LanguageTool checks* tile to Quick Settings. Tap it to pause; long-press it to see why checking is
   paused.

Some banking apps refuse to run while any accessibility service is enabled. Pausing may not be enough for them: turn the
service off in Android's accessibility settings and use the text-selection action meanwhile.

## Building

The build uses JDK 17, Gradle 8.11.1 (through the wrapper) and Android SDK platform 35.

**NixOS or any system with [devenv](https://devenv.sh)**

```sh
devenv shell
scripts/bootstrap-android-sdk.sh   # once: accepts the SDK licences, installs the SDK and creates the test emulator
./gradlew :app:assembleDebug
```

The writable SDK lives in `~/.local/share/android-sdk`, emulators in `~/.local/share/android-avd` and Gradle's caches in
`~/.cache/gradle`, all outside the checkout.

**Other systems**

Install JDK 17 and the Android SDK, set `ANDROID_HOME`, then run `./gradlew :app:assembleDebug`.

Build outputs are written to `.cache/build/<module>/`. The debug APK is
`.cache/build/app/outputs/apk/debug/app-debug.apk`.

### Release builds

`./gradlew :app:assembleRelease` signs the APK when `LT_KEYSTORE_PATH`, `LT_KEYSTORE_PASSWORD`, `LT_KEY_ALIAS` and
`LT_KEY_PASSWORD` are set, and leaves it unsigned otherwise. Keep using the same key: Android only keeps the
accessibility service enabled across in-place upgrades signed with the same key.

## Testing

```sh
./gradlew :policy-engine:test :session-core:test :lt-transport:test :editor-bridge:testDebugUnitTest :app:testDebugUnitTest
./gradlew :policy-engine:koverVerify :session-core:koverVerify :lt-transport:koverVerify
./gradlew ktlintCheck lintDebug && scripts/verify-privacy-invariants.sh
scripts/run-emulator-tests.sh
```

See [docs/testing/emulator_and_adb_setup.md](docs/testing/emulator_and_adb_setup.md) for the emulator and
physical-device setup.
