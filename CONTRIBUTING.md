# Contributing to LTAndroid

Bug reports, ideas and pull requests are welcome. For a larger change, please open an
[issue](https://github.com/clementpoiret/LTAndroid/issues) first, so that we can agree on the approach.

LTAndroid uses the MIT licence. By contributing, you agree that your contribution is published under the same licence.

## Report a bug

Open the Diagnostics page in the app, tap **Preview report**, read it, and add it to your issue. It contains no text
that you wrote, no sign-in details and no server address. It does name the apps you allowed if you used them recently.
Remove what you do not want to publish.

Please do not report a security problem in a public issue. Follow the [security policy](SECURITY.md) instead.

## Set up

[Build from source](docs/how-to/build-from-source.md) takes you from a fresh checkout to an installed app.
[Architecture](docs/explanation/architecture.md) explains how the parts fit together.

## Run the checks

Run these before you open a pull request:

```sh
./gradlew :policy-engine:test :session-core:test :lt-transport:test \
    :editor-bridge:testDebugUnitTest :app:testDebugUnitTest
./gradlew :policy-engine:koverVerify :session-core:koverVerify :lt-transport:koverVerify
./gradlew ktlintCheck lintDebug && scripts/verify-privacy-invariants.sh
```

If you change storage, the service, the pill, the card or the text-selection page, also run
`scripts/run-emulator-tests.sh`. [Run the tests](docs/how-to/run-the-tests.md) explains the emulator. If you change how
text is read or written, please also [test on a phone](docs/how-to/test-on-a-phone.md).

For every pull request, GitHub Actions runs all of these checks except those on a phone, and also a minified release
build. [`ci.yml`](.github/workflows/ci.yml) defines them.

## Style

- `./gradlew ktlintFormat` formats Kotlin code. Lines have at most 120 characters.
- Comments explain why the code is as it is, not what it does.
- Prefer the standard library and the libraries that the project already uses.
- Name a test after the behaviour that it protects.
- Text in the app lives in `app/src/main/res/values/`. Use short, plain sentences.
- Update the page in `docs/` that describes what you change. Each fact has one place there; other pages link to it.

## Privacy rules

A change must keep these rules. `scripts/verify-privacy-invariants.sh` checks some of them, and reviews check the rest.

- **Ask first.** `InputPolicyEngine` decides before any text is read. When something is unknown or fails, the answer is
  no. Keep the order of its rules.
- **Keep text in memory only.** Text that the service reads belongs to the `Session` object, so that it disappears with
  the session. Never write it to storage, saved instance state, logs, notifications or diagnostics.
- **Send text to one place.** It goes to the server that the user chose, and nowhere else: no fallback, no redirects, no
  telemetry, no crash reporting.
- **Do not log.** The main sources do not use `android.util.Log` or an HTTP logging library. Do not record the message
  of an exception, because it may quote text or sign-in details.
- **Keep diagnostics free of content.** They hold metadata only, and never name an app that the user has not allowed.
- **Protect sign-in details.** They are stored encrypted, belong to one server, and are never exported or shown again.
- **Keep other apps' keyboards open and the screen private.** The overlay never takes the focus, and windows that show
  the user's text or sign-in details block screenshots.
- **Add no permission** without discussing it first. `QUERY_ALL_PACKAGES` is not acceptable.
- **Do not rename or move** `LTAndroidAccessibilityService`: an update would turn the service off for every user. Do not
  change the application id either: Android would treat LTAndroid as a different app.

## Commit messages

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/):

```text
type(scope): summary
```

- The type is `feat`, `fix`, `refactor`, `perf`, `test`, `docs`, `build`, `ci` or `chore`.
- The scope is optional.
- The summary is in the imperative, in lower case and without a full stop at the end.

For example: `fix(bridge): wait for editors that answer late`.
