# Find out why text is not checked

Start in the text field where the pill is missing.

## Look at the state of LTAndroid

1. Tap into the text field.
2. Open **Diagnostics** without touching any other text field. The quickest way is a long press on the **LanguageTool
   checks** tile in Quick Settings.
3. Read the card at the top of the page. If it says anything other than **Checking is on**, tap its button and try
   again.

If the card says **Checking stopped after several crashes**, tap **Start checking again**. If that keeps happening,
share a report as described [below](#ask-for-help).

## Read "Last text field"

The section **Last text field** says what LTAndroid decided about the field you just used.

| It was skipped because | Do this |
| :-- | :-- |
| you have not allowed that app | Allow it on the **Apps** page. |
| the app marked it as private | [Check selected text](check-selected-text.md) instead. In Signal, you can also turn off its "Incognito Keyboard" setting. |
| checking was paused or had stopped after several crashes, or no server was set up | The text describes an older field. Go back to the field and repeat the steps above. |
| any other reason | LTAndroid never checks such fields. [What is never checked](../reference/what-is-never-checked.md) explains each reason. |

If it says **No text field has been opened since LTAndroid started.**, tap into the field again and repeat the steps
above.

## If LTAndroid could check the field

The section may say that LTAndroid **could check it**, although you see no pill. Go through these points:

- **There is nothing to correct.** The pill stays hidden when an automatic check finds no issue. Type a deliberate
  mistake to see it.
- **The text is very short.** Open **Checking** and lower **Shortest text to check**.
- **You swiped the pill away.** Leave the field and return to it.
- **You stopped for a minute.** LTAndroid forgets a text that you do not touch. Type on, and the pill returns.
- **The web page is very busy.** Android can then lose the report that the text has changed. Type on or move the cursor,
  and LTAndroid reads the text again.
- **The language is wrong.** See [Write in several languages](write-in-several-languages.md).
- **You switched to "Only when I tap".** Tap the pill that says **Check**.

## If the pill reports a problem

| The pill says | Do this |
| :-- | :-- |
| **Retry** | Tap it. If it returns, open **Backend** and tap **Test connection**. The result tells you what to check. |
| **Sign in** | Tap it and enter your sign-in details again. |

[Pill states](../reference/pill-and-card.md#pill-states) lists the exact causes.

## If it works at first and then stops

Your phone may be stopping LTAndroid in the background. The section **Last time LTAndroid stopped** in Diagnostics gives
the reason. [Keep it on](turn-on-the-accessibility-service.md#keep-it-on) shows how to prevent it.

## Ask for help

1. Open **Diagnostics** and tap **Preview report**.
2. Read the report. It contains no text that you wrote, no sign-in details and no server address, but it names allowed
   apps that you used recently.
3. Tap **Share**, or copy the parts you want into an
   [issue on GitHub](https://github.com/clementpoiret/LTAndroid/issues).
