# Build from source

This guide produces a debug APK, and optionally a release APK signed with your own key.

## With devenv, for example on NixOS

1. Get the source and enter the development shell:

   ```sh
   git clone https://github.com/clementpoiret/LTAndroid.git
   cd LTAndroid
   devenv shell
   ```

2. Install the Android SDK. You do this once.

   ```sh
   scripts/bootstrap-android-sdk.sh
   ```

   The script accepts the [Android SDK licences](https://developer.android.com/studio/terms) on your behalf. It also
   installs the emulator and creates the test device that [the tests](run-the-tests.md) use.

3. Build:

   ```sh
   ./gradlew :app:assembleDebug
   ```

The shell provides JDK 25 and all other tools. It keeps the SDK, the emulators and Gradle's caches [outside the
checkout](../reference/build-and-scripts.md#development-shell).

## On other systems

1. Install JDK 25. Gradle does not download one for you.
2. Install the [Android command-line tools](https://developer.android.com/studio#command-line-tools-only) and put
   `sdkmanager` on your `PATH`.
3. Set `ANDROID_HOME` to a folder that you can write to, and install the two packages that the build needs:

   ```sh
   export ANDROID_HOME="$HOME/android-sdk"
   sdkmanager --sdk_root="$ANDROID_HOME" "platforms;android-37.2" "build-tools;37.0.0"
   ```

   To run the emulator tests too, run `scripts/bootstrap-android-sdk.sh` instead. It also needs `avdmanager` on your
   `PATH`. The tests need two more folders there:

   ```sh
   export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
   ```

4. Build:

   ```sh
   ./gradlew :app:assembleDebug
   ```

## Find and install the APK

The debug APK is `.cache/build/app/outputs/apk/debug/app-debug.apk`.

To build it and install it on an attached phone or emulator in one go, run `./gradlew :app:installDebug`. The debug
build has its own application id, so it installs next to a release. [Test on a phone](test-on-a-phone.md) explains how
to attach a phone.

## Build a signed release

1. Keep your keystore outside the checkout, and tell the build where it is:

   ```sh
   export LT_KEYSTORE_PATH="$HOME/keys/ltandroid.jks"
   export LT_KEY_ALIAS="ltandroid"
   read -rs LT_KEYSTORE_PASSWORD && export LT_KEYSTORE_PASSWORD
   read -rs LT_KEY_PASSWORD && export LT_KEY_PASSWORD
   ```

   `read -rs` keeps the passwords out of your shell history. Set all four variables: the path alone decides whether the
   build configures signing.

2. Build:

   ```sh
   ./gradlew :app:assembleRelease
   ```

3. Check which key signed the APK:

   ```sh
   bash "$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs \
       .cache/build/app/outputs/apk/release/app-release.apk
   ```

Keep the key and use it for every later build. Android refuses to update an app with an APK that another key signed. You
would have to uninstall LTAndroid first, which deletes its settings and turns its accessibility service off.

Without `LT_KEYSTORE_PATH` the release APK is unsigned, and Android does not install it.

To publish a version of LTAndroid, follow [Publish a release](publish-a-release.md) instead.
