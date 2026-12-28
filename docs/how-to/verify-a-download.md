# Verify a download

An app that can read what you type should come from the right source. Check the APK on a computer before you install it
for the first time. If you do only one check, [check who signed it](#check-who-signed-it).

After the first installation, Android helps you: it refuses an update that another key signed.

The examples use version 0.1.0. Replace it with your version.

## Get the files

Download these two files from the [releases page](https://github.com/clementpoiret/LTAndroid/releases) into the same
folder:

- `LTAndroid-0.1.0.apk`, the app
- `SHA256SUMS`, its checksum

You do not need `LTAndroid-0.1.0-mapping.txt`. It is for developers.

## Check that the file is complete

Open a terminal in the folder and run the command for your system.

- Linux:

  ```sh
  sha256sum -c SHA256SUMS
  ```

- macOS:

  ```sh
  shasum -a 256 -c SHA256SUMS
  ```

  Both commands must print `LTAndroid-0.1.0.apk: OK`.

- Windows, in PowerShell:

  ```powershell
  Get-FileHash LTAndroid-0.1.0.apk
  Get-Content SHA256SUMS
  ```

  The two long values must be the same. Upper and lower case do not matter.

This check finds a damaged download. It does not prove who made the file, because the checksum comes from the same page.

## Check who signed it

The project signs every release with the same key. The SHA-256 fingerprint of its certificate is:

<!-- Maintainer: "Store the key on GitHub" in publish-a-release.md explains how to replace the placeholder. -->

```text
PLACEHOLDER: the signing key does not exist yet
```

As long as you see the placeholder, there is no official release. Do not trust an APK that claims to be one.

1. Install the Android SDK build tools. [Android Studio](https://developer.android.com/studio) includes them. With the
   [command-line tools](https://developer.android.com/studio#command-line-tools-only) alone, run:

   ```sh
   sdkmanager "build-tools;37.0.0"
   ```

   `apksigner` is then in the folder `build-tools/37.0.0` of your Android SDK. It needs Java.

2. Print the certificate:

   ```sh
   apksigner verify --print-certs LTAndroid-0.1.0.apk
   ```

3. Compare the value after `certificate SHA-256 digest:` with the fingerprint above. All 64 characters must be the same,
   and there must be no second signer. The line starts with `V3.0 Signer`, or `Signer #1` in older build tools.

## Check how it was built

GitHub records which workflow, from which commit, produced the APK. You need the [GitHub CLI](https://cli.github.com),
signed in to any GitHub account.

```sh
gh attestation verify LTAndroid-0.1.0.apk --repo clementpoiret/LTAndroid \
    --signer-workflow clementpoiret/LTAndroid/.github/workflows/release.yml \
    --source-ref refs/tags/v0.1.0
```

The command must end without an error. The APK then comes from the public source code at the tag `v0.1.0`, and nobody
changed it after the release workflow signed it.

## If a check fails

Do not install the APK. Delete it, download it again from the releases page and repeat the check. If it fails again,
report it as the [security policy](../../SECURITY.md) describes.
