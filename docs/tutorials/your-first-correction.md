# Your first correction

In this lesson you set up LTAndroid and correct one sentence in another app. You will see a small floating button report
a mistake, correct the mistake with one tap, and take the correction back.

## What you need

- A phone with Android 13 or newer and an internet connection.
- A [LanguageTool](https://languagetool.org) Premium account. If you run your own server instead, follow
  [Connect your own server](../how-to/connect-your-own-server.md) where this lesson connects LanguageTool.
- An app in which you can write a draft for yourself, such as a notes app.

## Install LTAndroid

1. On your phone, open the [releases page](https://github.com/clementpoiret/LTAndroid/releases) and download the APK of
   the latest version.
2. Open the downloaded file. If Android asks whether this app may install other apps, allow it and go back.
3. Tap **Install**, then **Open**.

LTAndroid opens with the page **Choose who checks your text**.

## Connect LanguageTool

1. In your browser, sign in on languagetool.org, open your account settings and create an API key. Copy it.
2. In LTAndroid, choose **LanguageTool Premium**.
3. Type the e-mail address of your account into **E-mail or username** and paste the key into **API key**.
4. Close the keyboard and tap **Test connection**. After a moment you see **The connection works**.
5. Tap **Save and continue**.

## Allow one app

The page **Choose your apps** lists the apps on your phone. All of them are turned off.

1. Type the name of your notes app into **Search apps**.
2. Turn on the switch next to it. Above the list you now read **1 app allowed**.
3. Close the keyboard and tap **Continue**.

## Turn on the service

The page **Turn on the writing assistant** says **The service is off**. Android protects this switch, so it takes two
tries. If the service turns on at the first try, go straight to the fourth point.

1. Tap **Open System Accessibility Settings**, choose **LTAndroid writing assistant** and try to turn it on. Android
   shows a message about a restricted setting. Close it.
2. Return to LTAndroid and tap **Open app info**. Tap ⋮ in the top corner and choose **Allow restricted settings**. If
   Android asks for your PIN or fingerprint, confirm.
3. Go back to LTAndroid and tap **Open System Accessibility Settings** again. Turn **LTAndroid writing assistant** on.
   Android describes what the service can do. Confirm.
4. Return to LTAndroid. The page now says **The service is on**. Tap **Continue**.
5. The last page, **Keep it running**, needs nothing from you today. Tap **Finish**.

The Diagnostics page opens. At its top you read **Checking is on**.

## Make a mistake

1. Open your notes app, start a new note and tap into its text.
2. Type this sentence, including the full stop:

   ```text
   This is an test.
   ```

3. Stop typing and watch the space above your keyboard.

After about a second, a small button appears at the right edge. It may show a turning ring first, then the number **1**.
This is the pill. It tells you that LanguageTool found one issue.

<img src="../images/tutorial-pill.png" width="300" alt="A note with the text This is an test. The pill at the right edge above the keyboard shows the number 1">

## Correct it

1. Tap the pill. A card opens above the keyboard. It shows your sentence with **an** underlined, an explanation and the
   suggestion **a**.
2. Tap **a**.

Your sentence now reads "This is a test." The card is gone, and the pill shows a tick and **Undo**.

<img src="../images/tutorial-card.png" width="300" alt="The open correction card marks the word an, explains the mistake and suggests a">

## Take it back

1. Tap **Undo**. The word "an" is back, and the pill shows **1** again.
2. Tap the pill and tap **a** once more.

## Leave the note

Go to your home screen. The pill disappears, and LTAndroid forgets your sentence.

You have set up LTAndroid, corrected a text without leaving the app you wrote it in, and undone a correction.

## If your phone shows something else

- **The pill has a copy icon.** This app does not take corrections from other apps. Allow another app on the **Apps**
  page and repeat the lesson from "Make a mistake".
- **No pill appears.** Follow [Find out why text is not checked](../how-to/find-out-why-text-is-not-checked.md).

## Where to go next

- [Choose apps and their options](../how-to/choose-apps.md)
- [Check selected text](../how-to/check-selected-text.md), even while the service is off
- [Write in several languages](../how-to/write-in-several-languages.md)
- [What LTAndroid does with your text](../explanation/privacy.md)
