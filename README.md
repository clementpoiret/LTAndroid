<div align="center">

<img src="docs/images/icon.svg" width="96" alt="">

# LTAndroid

**LanguageTool in the apps you already write in.**

Spelling and grammar checks for Android, with the keyboard you like and a server you choose.

[Download](https://github.com/clementpoiret/LTAndroid/releases/latest) ·
[Get started](docs/tutorials/your-first-correction.md) ·
[Documentation](docs/README.md)

[![CI](https://github.com/clementpoiret/LTAndroid/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/clementpoiret/LTAndroid/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-1F5FA8)](LICENSE)
![Android 13 or newer](https://img.shields.io/badge/Android-13%2B-1F5FA8)

<img src="docs/images/pill.png" width="250" alt="A small pill above the keyboard shows that two issues were found">
&nbsp;
<img src="docs/images/card.png" width="250" alt="The correction card explains each issue and offers a replacement">
&nbsp;
<img src="docs/images/text-selection.png" width="250" alt="A selected text is checked on a page of its own">

</div>

## Write. Tap. Done.

You type as usual. When LanguageTool finds something, a small pill appears above your keyboard. Tap it, choose the
correction, and LTAndroid changes the word in place. Your keyboard stays open, and one tap undoes it.

- **Keep your keyboard.** LTAndroid works next to it and does not replace it.
- **Fix it where you wrote it.** Each change is checked before and after it is made. Where an app does not allow that,
  you copy the correction with one tap.
- **Check any selection.** Select text and choose **Check with LanguageTool**, even while automatic checks are off.
- **Write in several languages.** Let LanguageTool detect the language, or set it for each app.
- **Teach it your words.** Your dictionary and the rules you turn off apply everywhere.

## Your text is your business

- **You choose the server:** your LanguageTool Premium account or
  [your own server](docs/how-to/connect-your-own-server.md). There is no other one in between.
- **You choose the apps.** Nothing is read until you allow an app, and fields marked as passwords or private are
  [always skipped](docs/reference/what-is-never-checked.md).
- **Nothing is collected.** No tracking, no analytics, no crash reports, no account with us.

[What LTAndroid does with your text](docs/explanation/privacy.md)

## Get it

You need Android 13 or newer, and LanguageTool Premium or a LanguageTool server.

1. Download the APK from the [latest release](https://github.com/clementpoiret/LTAndroid/releases/latest) and,
   if you like, [verify it](docs/how-to/verify-a-download.md).
2. Follow [Your first correction](docs/tutorials/your-first-correction.md). It takes you from the installation to a
   corrected sentence.

To get updates as well, add LTAndroid to [Obtainium](https://obtainium.imranr.dev). It installs new releases straight
from GitHub.

[<img src="docs/images/obtainium.png" width="161" alt="Get it on Obtainium">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.clementpoiret.ltandroid%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fclementpoiret%2FLTAndroid%22%2C%22author%22%3A%22clementpoiret%22%2C%22name%22%3A%22LTAndroid%22%7D)

## Free and open source

LTAndroid is released under the [MIT license](LICENSE). [Contributions](CONTRIBUTING.md) are welcome. To see how it is
built, start with the [architecture](docs/explanation/architecture.md). Please report security problems
[in private](SECURITY.md).

LTAndroid is an independent project. It is not affiliated with or endorsed by LanguageTool.
