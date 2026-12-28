# LTAndroid documentation

LTAndroid checks spelling and grammar in the Android apps you already write in, with your LanguageTool Premium account
or your own LanguageTool server.

If you are new here, start with [Your first correction](tutorials/your-first-correction.md).

## Tutorial

Learn LTAndroid by using it.

- [Your first correction](tutorials/your-first-correction.md): set up LTAndroid and correct one sentence.

## How-to guides

Get one thing done.

Set up:

- [Verify a download](how-to/verify-a-download.md): make sure that an APK is genuine before you install it.
- [Turn on the accessibility service](how-to/turn-on-the-accessibility-service.md): get past Android's restricted
  setting.
- [Connect LanguageTool Premium](how-to/connect-languagetool-premium.md): use your paid account.
- [Connect your own server](how-to/connect-your-own-server.md): use a LanguageTool server that you run.
- [Move your settings to another phone](how-to/move-settings-to-another-phone.md): export and import a backup.

Write:

- [Choose apps and their options](how-to/choose-apps.md): decide where text is checked, and how.
- [Check selected text](how-to/check-selected-text.md): check a text without the accessibility service.
- [Write in several languages](how-to/write-in-several-languages.md): set regional spelling and switch languages.
- [Silence words and rules](how-to/silence-words-and-rules.md): stop unwanted remarks.
- [Pause checking and use banking apps](how-to/pause-checking.md): switch checking off for a while.
- [Find out why text is not checked](how-to/find-out-why-text-is-not-checked.md): when the pill does not appear.

Contribute:

- [Build from source](how-to/build-from-source.md): compile the app.
- [Run the tests](how-to/run-the-tests.md): on your computer and on an emulator.
- [Test on a phone](how-to/test-on-a-phone.md): connect a phone and go through the checks.
- [Simulate server failures](how-to/simulate-server-failures.md): see how the app reacts to errors.
- [Publish a release](how-to/publish-a-release.md): build, sign and publish a version.

## Reference

Look up a fact.

The app:

- [Settings](reference/settings.md): every setting, its default and its effect.
- [Pill and correction card](reference/pill-and-card.md): states, gestures and buttons.
- [Text-selection page](reference/text-selection-page.md): what applies there, its buttons and messages.
- [What is never checked](reference/what-is-never-checked.md): the rules for skipped text fields.
- [Status, tile and diagnostics](reference/status-and-diagnostics.md): whether checking runs, and what a report
  contains.
- [Server connection](reference/server-connection.md): addresses, sign-in, requests, test results and failures.
- [Permissions and stored data](reference/permissions-and-stored-data.md): what the app may do and what it keeps.
- [Limits](reference/limits.md): requirements, sizes and time limits.

The project:

- [Build and scripts](reference/build-and-scripts.md): build types, variables, tasks and scripts.
- [Diagnostics output](reference/diagnostics-output.md): the technical state report, field by field.

## Explanation

Understand the reasons.

The app:

- [What LTAndroid does with your text](explanation/privacy.md): where text goes and what stays in memory.
- [Why an accessibility service](explanation/why-an-accessibility-service.md): the other ways, and what this one costs.
- [Why some corrections are only offered as a copy](explanation/why-some-corrections-are-copied.md): when a direct
  change is not safe.

The project:

- [Architecture](explanation/architecture.md): the modules and how they work together.
- [How in-place correction works](explanation/how-in-place-correction-works.md): how a correction is written and
  verified.
