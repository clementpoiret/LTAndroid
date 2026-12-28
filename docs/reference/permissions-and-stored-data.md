# Permissions and stored data

## Permissions

| Permission | Use |
| :-- | :-- |
| `INTERNET` | Sends text to your server. |
| `ACCESS_NETWORK_STATE` | Notices a network change, so that a check can be tried again. |

LTAndroid asks for no other permission. In particular, it does not ask to show notifications, to display over other apps
or to list all installed packages. It sees apps with a launcher icon, and apps that provide a keyboard, autofill or
credentials.

## Accessibility service

You turn the service **LTAndroid writing assistant** on and off in Android's settings. While it is on and
[checking runs](status-and-diagnostics.md#status), LTAndroid uses it to:

- read the text around the cursor in the text field that you are using
- write a correction into that field
- show the pill and the correction card
- learn where the keyboard is
- notice when you leave the text field
- ask Android whether the field in use is marked as sensitive

Some apps, such as those built with Jetpack Compose, may not tell Android which field is in use. In an app that you
allow, LTAndroid then goes through the elements of that screen to find the field. Android's answers include the text of
these elements. LTAndroid does not look at it and drops it after the search.

While checking runs, Android tells LTAndroid about every text field that you enter: which app it belongs to and what
kind of field it is. LTAndroid needs this to decide. In an app that is not allowed, it reads no text and does not record
the name of the app.

Except for password fields, Android's message also holds text around the cursor, whether the app is allowed or not.
LTAndroid cannot turn this off. It does not look at that text.

The service declares to Android that it is not a tool for people with disabilities (`isAccessibilityTool="false"`).
Android 14 and later then hides from it what apps mark as sensitive.

## Data on the phone

| Data | Kept as | Until |
| :-- | :-- | :-- |
| Sign-in details | encrypted, with a key from the Android Keystore | you save another server, import a backup for another server, or clear the app's storage |
| Settings, server address, pill position | plain text in the app's private storage | you change them |
| Apps that you allow or once allowed, with their options | database in the app's private storage | you import a backup or clear the app's storage |
| Dictionary, disabled rules | database in the app's private storage | you remove the word or turn the rule on again, import a backup, or clear the app's storage |
| Text being checked, issues, undo step | memory only | LTAndroid [forgets the text](pill-and-card.md#when-ltandroid-forgets-a-text), or the text-selection page closes |
| Recent activity | memory only, without text | the app ends |

Words that you add to the dictionary are the only parts of your texts that LTAndroid stores.

Text that you copy from the card or the text-selection page goes to Android's clipboard. It is marked as sensitive, so
that Android hides it in the preview.

## Backup and transfer by Android

LTAndroid does not take part in Android's cloud backup. Sign-in details are also excluded from a direct transfer to a
new phone. On some phones, such a transfer can still copy the
[other data](https://developer.android.com/identity/data/autobackup).

## Screenshots

Android blocks screenshots and screen recordings of the pill, the correction card, the text-selection page, the setup
and the Backend page.
