# Emulator and ADB setup

## Android SDK and test emulator

Run once, from inside `devenv shell` on NixOS or with the Android Command-Line Tools on `PATH` elsewhere:

```sh
scripts/bootstrap-android-sdk.sh
```

The script accepts the Android SDK licences on your behalf, installs platform 35, build-tools 35.0.0, platform-tools, the
emulator and the `google_apis` x86_64 system image into `$ANDROID_HOME`, and creates the `ltandroid-api35` emulator. It
is safe to run again.

### KVM on NixOS

The emulator needs hardware virtualisation. Check access with:

```sh
test -r /dev/kvm -a -w /dev/kvm && echo "KVM is available"
```

If it is not available, enable virtualisation in the firmware, load the module for your CPU and join the `kvm` group:

```nix
boot.kernelModules = [ "kvm-amd" ]; # or "kvm-intel"
users.users.<name>.extraGroups = [ "kvm" ];
```

### Instrumented tests

```sh
scripts/run-emulator-tests.sh
```

This starts `ltandroid-api35` without a window, or reuses an emulator that is already attached, runs the storage and app
suites, and stops the emulator if it started it. To watch a run, start the emulator yourself first:

```sh
emulator -avd ltandroid-api35
```

## Connecting a phone

1. In *Settings → About phone*, tap *Build number* seven times to unlock *Developer options*.
2. **USB:** turn on *USB debugging*, plug the phone in and accept the fingerprint prompt.
   **Wi-Fi:** turn on *Wireless debugging*, choose *Pair device with pairing code*, then run
   `adb pair <ip>:<pairing-port>` followed by `adb connect <ip>:<port>`. The two ports are different.
3. `adb devices` should list the phone as `device`. With several devices attached, select one with
   `export ANDROID_SERIAL=<serial>`.

If the phone shows up as `no permissions` on a NixOS release with systemd older than 258, add
`programs.adb.enable = true;` and join the `adbusers` group. Newer releases need no setup and no longer have that option.

## Simulating server failures

`adb reverse` exposes a server on your computer to the phone as `127.0.0.1`:

```sh
adb reverse tcp:18080 tcp:18080
```

Then configure `http://127.0.0.1:18080` as the self-hosted server and run one of these:

| Situation | Command on your computer | Expected pill |
| :--- | :--- | :--- |
| Rate limited | `while true; do printf 'HTTP/1.1 429 Too Many Requests\r\nRetry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n' \| nc -l 18080; done` | Throttled for 30 s, then checks again |
| Wrong credentials | `while true; do printf 'HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n' \| nc -l 18080; done` | Authentication error |
| Unreachable | stop the server, or `adb reverse --remove tcp:18080` | Offline; after 3 failures requests pause for 30 s, then 60 s, 2 min, 5 min and at most 15 min |

Tapping the pill retries at once and clears the pause, except after wrong credentials, where it opens the backend
settings. A network change also clears the pause, but the next check still waits for you to type or tap.

## Physical-device checklists

Both checklists use the debug build (`io.github.clementpoiret.ltandroid.debug`) and Gboard. Test text is typed into real
apps, so use a note-to-self conversation and do not send anything you would not want to keep.

### 1. Gboard feasibility check

This decides whether verified in-place replacement can be the primary experience. It does not use the overlay.

1. `scripts/run-adb-smoke.sh install`, open LTAndroid once, then enable its accessibility service using the
   restricted-settings steps in the [README](../../README.md#installing).
2. Allow the app under test. Without a URL, text is read on the device and never sent:

   ```sh
   scripts/run-adb-smoke.sh configure org.thoughtcrime.securesms,com.whatsapp,com.mattermost.rn,com.facebook.orca,com.instagram.android,com.discord,com.google.android.apps.messaging,com.android.chrome,md.obsidian
   ```

   As no server is configured, the pill asks you to sign in. Ignore it.
3. Turn off *Auto-correction* in Gboard's *Text correction* settings, or it fixes the typo before the command can.
4. In each app, focus a message field, type `I will send teh` **without** a trailing space, and run:

   ```sh
   scripts/run-adb-smoke.sh replace teh the      # the word is still being composed by Gboard
   ```

5. Type `teh cat sat here ` and run the same command (the word is no longer being composed). Repeat with an emoji and an
   `@mention` before the typo.
6. Record `lastEditOutcome` for each. `APPLIED_VERIFIED` is a pass. `STALE_ABORTED` means that `teh` was not in the text,
   and `CONNECTION_LOST` or `SURROUNDING_TEXT_NULL` that no text could be read in time, so check the field and repeat.
   With any other value, that editor gets the copy button instead.
7. `scripts/run-adb-smoke.sh status` shows `lastGateVerdict`. Check that a password field, an incognito tab and Signal
   with *Incognito Keyboard* enabled are all denied, and that `volatileTextBuffersEmpty` is `true` after leaving a field.
8. `scripts/run-adb-smoke.sh reset`, and turn *Auto-correction* back on.

**Go:** native, Compose and React Native message fields reach `APPLIED_VERIFIED` with Gboard active.
**No-go:** the major messaging apps do not. The copy button and the text-selection action become the primary experience.

### 2. Release checklist

Configure a real backend in the app, allow the apps under test, and use `scripts/run-adb-smoke.sh status` to inspect the
state. For each of Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome and Obsidian:

- [ ] The pill appears above the keyboard after a typo, and opening the card keeps the keyboard open.
- [ ] Fixing the word being composed and an earlier word both work, and *Undo* restores the text.
- [ ] A typo after an emoji and after an `@mention` is replaced at the right place.
- [ ] The pill disappears when the message is sent or the chat is left, and `volatileTextBuffersEmpty` is `true`.

Once per device:

- [ ] A draft longer than 5,000 characters is checked around the cursor without cutting a sentence.
- [ ] Signal with *Incognito Keyboard* enabled is denied, and Diagnostics explains why. On Android 14 or newer, a field
      marked `accessibilityDataSensitive` is denied.
- [ ] The Quick Settings tile pauses and resumes, its subtitle follows, `dormantProfile` is `true` while paused, and a
      long press opens Diagnostics.
- [ ] *Check with LanguageTool* works from a text selection while checking is paused.
- [ ] The 429, 401 and unreachable situations above behave as described, and checking recovers afterwards.

Once per release, because every test above uses the debug build and only releases are minified:

- [ ] The signed release APK can be set up, corrects a typo in place, checks a text selection, and still checks with
      authentication after its process was stopped and started again.
