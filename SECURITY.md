# Security policy

## Report a vulnerability

Please do not open a public issue. Use the
[private report form](https://github.com/clementpoiret/LTAndroid/security/advisories/new) instead. Only you and the
maintainer can read the report. You need a GitHub account.

Describe what happens, how to repeat it, and which versions of LTAndroid and Android you use. Leave out your own texts,
your sign-in details and the address of your server.

One person maintains LTAndroid, so please allow some time for an answer.

## What to report

LTAndroid can read text in other apps. These problems matter most:

- It reads a field that it [should never read](docs/reference/what-is-never-checked.md).
- Text or sign-in details reach anything other than the server that the user chose.
- Text that the service read is written to storage, logs or diagnostics.
- Another app can read the stored sign-in details, or change text through LTAndroid.
- An APK that is not a genuine release passes the checks in [Verify a download](docs/how-to/verify-a-download.md).

Problems in LanguageTool itself belong to the [LanguageTool project](https://github.com/languagetool-org/languagetool).

## Supported versions

Only the newest release gets security fixes.
