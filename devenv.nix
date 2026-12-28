{ pkgs, inputs, ... }:

let
  androidPkgs = import inputs.nixpkgs {
    inherit (pkgs.stdenv.hostPlatform) system;
    config = {
      allowUnfree = true;
      android_sdk.accept_license = true;
    };
  };

  androidTools =
    (androidPkgs.androidenv.composeAndroidPackages {
      cmdLineToolsVersion = "24.0";
      buildToolsVersions = [ "37.0.0" ];
      platformVersions = [ ];
      includeEmulator = false;
      includeSystemImages = false;
      includeNDK = false;
    }).androidsdk;

  androidSdkRoot = "${androidTools}/libexec/android-sdk";
  cmdlineToolsBin = "${androidSdkRoot}/cmdline-tools/24.0/bin";

  # Google ships adb and the emulator as FHS-linked binaries inside the writable SDK.
  android-fhs = pkgs.buildFHSEnv {
    name = "android-fhs";
    targetPkgs =
      p: with p; [
        glibc
        zlib
        ncurses5
        stdenv.cc.cc.lib
        libGL
        libpulseaudio
        alsa-lib
        dbus
        fontconfig
        freetype
        nss
        nspr
        expat
        libbsd
        libxkbcommon
        libx11
        libxext
        libxrender
        libxtst
        libxi
        libxcursor
        libxdamage
        libxfixes
        libxrandr
      ];
    runScript = "bash";
  };
in
{
  # androidTools stays out of `packages` so its Nix-store adb never shadows the SDK one.
  packages = [
    pkgs.git
    pkgs.jdk25
    pkgs.jq
    pkgs.netcat
    pkgs.python3
    pkgs.gradle_9
    android-fhs
  ];

  env.JAVA_HOME = "${pkgs.jdk25.home}";
  env.GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${androidSdkRoot}/build-tools/37.0.0/aapt2";

  scripts.sdkmanager.exec = ''exec ${cmdlineToolsBin}/sdkmanager "$@"'';
  # avdmanager derives the SDK root from its own location, which would be the image-less Nix store copy.
  scripts.avdmanager.exec = ''
    export AVDMANAGER_OPTS="-Dcom.android.sdkmanager.toolsdir=$ANDROID_HOME/cmdline-tools/24.0"
    exec ${cmdlineToolsBin}/avdmanager "$@"
  '';
  scripts.adb.exec = ''exec android-fhs -c 'exec "$ANDROID_HOME/platform-tools/adb" "$@"' -- "$@"'';
  scripts.emulator.exec = ''exec android-fhs -c 'exec "$ANDROID_HOME/emulator/emulator" "$@"' -- "$@"'';

  enterShell = ''
    export ANDROID_HOME="$HOME/.local/share/android-sdk"
    export ANDROID_AVD_HOME="$HOME/.local/share/android-avd"
    export GRADLE_USER_HOME="$HOME/.cache/gradle"
  '';

  enterTest = ''
    java -version
    git --version
  '';
}
