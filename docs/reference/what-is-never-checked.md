# What is never checked

LTAndroid decides for each text field whether it may read it. It goes through the rules below from top to bottom, and
the first one that applies counts. If none applies, the field is checked.

**Last text field** in Diagnostics shows the outcome for the field used last.

| # | The field is skipped if | Text in Diagnostics |
| :-- | :-- | :-- |
| 1 | no server is set up, or its sign-in details are missing | "no server was set up, or its sign-in details were missing" |
| 2 | checking stopped after several crashes | "checking had stopped after several crashes" |
| 3 | checking is paused | "checking was paused" |
| 4 | it belongs to LTAndroid, to a keyboard, or to an app that fills in passwords and is not a web browser | "it belonged to a keyboard, a password or autofill app, or LTAndroid itself" |
| 5 | the app is not allowed, or Android does not say which app it is | "you have not allowed that app" |
| 6 | the app offers no normal text field | "the app did not offer a normal text field there" |
| 7 | it is made for a password, number, PIN, phone number, date, time, web address or e-mail address, or is of an unknown kind | "it asked for a password, number, phone number, date, e-mail or web address" |
| 8 | the app asks keyboards not to learn from it | "the app marked it as private" |
| 9 | Android reports it as a password field or, on Android 14 and later, as sensitive | "the app marked it as sensitive or hides it from accessibility services" |
| 10 | it stays invisible to accessibility services for a second | the same text as rule 9 |

Allowing an app affects rule 5 only. No setting turns off rules 4 and 6 to 10.

## Notes

- Rule 4 treats an app as a web browser if it opens any web address and has no accessibility service of its own. A
  password manager with a built-in browser usually has one, so it stays skipped.
- In a browser that also fills in passwords for other apps, only text on web pages is checked. Its own screens, such as
  settings and saved passwords, fall under rule 4.
- Rule 8 covers private tabs of browsers that mark them this way, and Signal while its "Incognito Keyboard" setting is
  on. LTAndroid cannot recognise a private tab that is not marked.
- In apps built with Jetpack Compose, rule 9 counts a mark on the text field itself, but not one on an element around it.
- Rule 10 also skips the few editors without support for accessibility services.
- Fields for names, postal addresses and e-mail subjects count as normal text and are checked.
- LTAndroid goes by what an app or a web page says about its field. A field for a card number or a one-time code that is
  described as normal text is checked if you allowed the app.
- While checking is paused or cannot run, LTAndroid does not look at any field. Diagnostics then still shows an earlier
  one.

## Text that you select

These rules do not apply to the [text-selection page](text-selection-page.md). It checks any text that you select and
send to it.
