# Run the tests

You need a checkout that [builds](build-from-source.md). To see what each suite protects, read [Test
suites](../reference/build-and-scripts.md#test-suites).

## Without a device

Run the unit tests:

```sh
./gradlew :policy-engine:test :session-core:test :lt-transport:test \
    :editor-bridge:testDebugUnitTest :app:testDebugUnitTest
```

Check the test coverage of the three modules that do not depend on Android:

```sh
./gradlew :policy-engine:koverVerify :session-core:koverVerify :lt-transport:koverVerify
```

Check the code style, Android lint and the privacy rules:

```sh
./gradlew ktlintCheck lintDebug && scripts/verify-privacy-invariants.sh
```

`./gradlew ktlintFormat` corrects most style problems.

To run one class, name it:

```sh
./gradlew :session-core:test --tests '*SessionControllerTest'
```

## On an emulator

The storage tests and the end-to-end tests need Android. The test device is an x86-64 image, so your computer needs an
x86-64 processor.

1. Install the emulator and create its test device, `ltandroid-api35`. You do this once. Outside `devenv shell`, first
   [put the Android tools on your `PATH`](build-from-source.md#on-other-systems).

   ```sh
   scripts/bootstrap-android-sdk.sh
   ```

2. On Linux, check that the emulator can use hardware virtualisation:

   ```sh
   test -r /dev/kvm -a -w /dev/kvm && echo "KVM is available"
   ```

   If this prints nothing, follow [Give the emulator access to KVM](#give-the-emulator-access-to-kvm).

3. Run both suites:

   ```sh
   scripts/run-emulator-tests.sh
   ```

The script starts the emulator without a window and stops it at the end. If an emulator is already attached, the script
uses that one and leaves it running.

### Watch a run

Start the emulator yourself in a second terminal, wait for its home screen, then run the script:

```sh
emulator -avd ltandroid-api35
```

### Run one end-to-end class

1. Start the emulator as above.
2. Point the tools at it, so that they leave an attached phone alone:

   ```sh
   export ANDROID_SERIAL=emulator-5554
   ```

3. Install the app that contains the test editors, and let Android show the on-screen keyboard:

   ```sh
   ./gradlew :test-harness:installDebug
   adb shell settings put secure show_ime_with_hard_keyboard 1
   ```

4. Run the class. Add `#` and a method name to run a single test.

   ```sh
   ./gradlew :app:connectedDebugAndroidTest \
       -Pandroid.testInstrumentationRunnerArguments.class=io.github.clementpoiret.ltandroid.EndToEndOverlayTest
   ```

   Afterwards Gradle uninstalls the debug app. If you had set it up on this emulator, its settings are gone.

## Read the results

Gradle prints the path of the HTML report when a test fails. All reports are below `.cache/build/<module>/reports/`.

If the emulator does not start, read its log. `scripts/run-emulator-tests.sh` prints the path.

## Give the emulator access to KVM

1. Turn on virtualisation in your computer's firmware settings.
2. Load the KVM module for your processor and join the `kvm` group. On NixOS, add this to your system configuration:

   ```nix
   boot.kernelModules = [ "kvm-amd" ]; # or "kvm-intel"
   users.users.<name>.extraGroups = [ "kvm" ];
   ```

3. Rebuild the system if you use NixOS. Then log out and in again, so that the new group applies.
