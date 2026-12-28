# Test on a phone

The automated tests use an emulator and editors made for testing. This guide checks LTAndroid on a real phone, with a
real keyboard and real apps. Use a phone with Android 13 or newer, and Gboard as its keyboard.

The app names below are apps to try. They do not say that LTAndroid works there. You type into real apps, and some
checks send a message, so use a conversation with yourself.

You need `adb` from Android's platform tools, and `jq`. `devenv shell` provides both once the
[Android SDK is installed](build-from-source.md).

## Connect the phone

1. On the phone, open **Settings > About phone** and tap **Build number** seven times. This unlocks **Developer
   options**.
2. Connect it in one of two ways:
   - **USB:** turn on **USB debugging**, plug the phone in and accept the fingerprint prompt.
   - **Wi-Fi:** turn on **Wireless debugging** and choose **Pair device with pairing code**. Then run the two commands
     below. The two ports are different.

     ```sh
     adb pair <ip>:<pairing-port>
     adb connect <ip>:<port>
     ```

3. Run `adb devices`. It should list the phone as `device`.
4. If several devices are attached, select the phone with `export ANDROID_SERIAL=<serial>`.

If the phone shows up as `no permissions` on a NixOS release with systemd older than 258, add this to your system
configuration:

```nix
programs.adb.enable = true;
users.users.<name>.extraGroups = [ "adbusers" ];
```

Newer releases need no setup and no longer have that option.

## Install the debug build

1. Build and install it:

   ```sh
   scripts/run-adb-smoke.sh install
   ```

2. Open LTAndroid once.
3. [Turn on the accessibility service](turn-on-the-accessibility-service.md).

The debug build installs next to a release and has its own settings. If you have both, turn on the service of the debug
build only, because `scripts/run-adb-smoke.sh` talks to that one.

## Check that apps accept direct corrections

This check shows in which apps LTAndroid can correct text in place. It decides whether that can be the main way to use
LTAndroid. It needs no server and does not use the pill.

1. Allow the apps to try. Without a server address, LTAndroid reads the text on the phone and sends nothing.

   ```sh
   scripts/run-adb-smoke.sh configure org.thoughtcrime.securesms,com.whatsapp,com.mattermost.rn,com.facebook.orca,com.instagram.android,com.discord,com.google.android.apps.messaging,com.android.chrome,md.obsidian
   ```

   As no server is set up, the pill asks you to sign in. Ignore it.

2. In Gboard's settings, open **Text correction** and turn **Auto-correction** off. Otherwise Gboard corrects the typo
   before the command can.
3. In each app, tap a message field and type `I will send teh` **without** a space at the end. Gboard is then still
   composing the last word. Within a minute, run:

   ```sh
   scripts/run-adb-smoke.sh replace teh the
   ```

4. Type `teh cat sat here ` with a space at the end, and run the same command. The word is now no longer being composed.
5. Repeat with an emoji before the typo, and with an `@mention` before it.
6. Write down `lastEditOutcome` each time:
   - `APPLIED_VERIFIED`: the app passes.
   - `STALE_ABORTED`: the text did not contain `teh`. Check the field and repeat.
   - `CONNECTION_LOST` or `SURROUNDING_TEXT_NULL`: no allowed field was open, or the app did not answer in time. Look at
     the field first, because the text may have changed after all. Then repeat.
   - Any other value: LTAndroid offers a copy button in this editor instead. The [list of
     outcomes](../reference/diagnostics-output.md#edit-outcomes) explains each value.
7. In apps from the list above, open a password field, a text field in an incognito tab of Chrome, and a Signal chat
   with **Incognito Keyboard** turned on. For each one, run:

   ```sh
   scripts/run-adb-smoke.sh status
   ```

   `lastGateVerdict` must be `DENIED_SENSITIVE_INPUT_TYPE` for the password field and `DENIED_INCOGNITO_IME_FLAG` for
   the other two.

8. Leave a text field and run `status` again. `volatileTextBuffersEmpty` must be `true`.
9. Clean up: run `scripts/run-adb-smoke.sh reset`, and turn **Auto-correction** back on.

**Pass:** message fields built with native views, Compose and React Native reach `APPLIED_VERIFIED` while Gboard is
active.

**Fail:** the major messaging apps do not. The copy button and the text-selection action then have to become the main
way.

## Check a release

Set up a real server in the debug build and allow the apps to try. Use `scripts/run-adb-smoke.sh status` to look at the
state.

For each of Signal, WhatsApp, Mattermost, Messenger, Instagram, Discord, Google Messages, Chrome and Obsidian:

- [ ] The pill appears above the keyboard after a typo, and opening the card keeps the keyboard open.
- [ ] Correcting the word that Gboard is still composing works, and so does correcting an earlier word. **Undo**
      restores the text.
- [ ] A typo after an emoji and a typo after an `@mention` are replaced at the right place.
- [ ] The pill disappears when you send the message or leave the chat, and `volatileTextBuffersEmpty` is `true`.

Once for each phone:

- [ ] A draft longer than 5,000 characters is checked around the cursor, without cutting a sentence.
- [ ] Signal with **Incognito Keyboard** turned on is skipped, and the Diagnostics page explains why.
- [ ] On Android 14 or newer, both data-sensitive fields of the [test
      harness](../reference/build-and-scripts.md#test-harness) are skipped, the native one and the Compose one.
- [ ] The Quick Settings tile pauses and resumes, and its subtitle follows. `dormantProfile` is `true` while paused. A
      long press opens the Diagnostics page.
- [ ] **Check with LanguageTool** works from a text selection while checking is paused.
- [ ] LTAndroid behaves as described in [Simulate server failures](simulate-server-failures.md), and recovers
      afterwards.

Once for each release, because every check above uses the debug build and only the release build is minified:

- [ ] The signed release APK can be set up.
- [ ] It corrects a typo in place.
- [ ] It checks a text selection.
- [ ] It still signs in to the server after its process was stopped and started again.

`scripts/run-adb-smoke.sh` does not reach the release build. Look at its Diagnostics page instead, or read its
[diagnostics output](../reference/diagnostics-output.md) with adb.
