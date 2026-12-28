# Pill and correction card

The pill is a small floating button above the app in use. The correction card opens from it. Both are shown only for
text fields that LTAndroid [may check](what-is-never-checked.md). Neither takes the keyboard away.

## Pill states

| Pill | Meaning | Tap |
| :-- | :-- | :-- |
| no pill | The field is not checked, the text is empty, LTAndroid waits for a pause in typing, or an automatic check found nothing. | |
| spelling icon in a turning ring | A check is running. While no pill is visible, it appears only if the check takes longer than half a second. | nothing |
| spelling icon, **Check** | The text has not been checked. Shown with **Only when I tap**. | starts a check |
| spelling icon, number | That many issues were found. | opens the card |
| copy icon, number | Issues were found, and their corrections can only be [copied](#when-corrections-can-only-be-copied). | opens the card |
| copy icon, **Copy** | No issue is left, but the text from before a doubtful correction can be copied. | opens the card |
| tick, **No issues** | A check started by a tap found nothing. Shown for 1.5 seconds. | nothing |
| tick, **Undo** | The last issue was corrected. Shown until the text changes. | takes the correction back |
| clock icon, **Retry** | The server asked for a pause (HTTP 429). LTAndroid tries again by itself. | tries now |
| offline icon, **Retry** | The server could not be reached, or it answered with an error such as 400, 404 or 500. | tries now |
| warning icon, **Retry** | There is a certificate problem, a redirect, an answer that is not from LanguageTool, or the server refused the text as too long (HTTP 413). | tries now |
| lock icon, **Sign in** | The server refused the sign-in details (HTTP 401 or 403). | opens the Backend page |

After an offline or warning state, the next check starts when you type or tap.
[Server connection](server-connection.md#when-the-server-fails) describes retries and pauses.

Android can drop the report of a change on a very busy web page. LTAndroid then notices the new text only when you type
again or move the cursor.

## Gestures

| Gesture | Effect |
| :-- | :-- |
| Drag up or down | Moves the pill. When released, it goes to the nearer side of the screen. Portrait and landscape have separate positions. |
| Swipe left or right | Hides the pill until the text field is left and entered again. A short vibration tells when the swipe is far enough. A shorter one has no effect. |
| Long press | The same as a tap. |

Screen readers offer the actions **Hide for this text field**, **Move up**, **Move down** and **Move to the other side**
instead.

The pill starts at the right side, just above the keyboard.

## When LTAndroid forgets a text

The pill disappears, and the text, its issues and the undo step are dropped, when:

- you leave the text field or the app
- the screen turns off
- you swipe the pill away
- checking is paused, the accessibility service is turned off, or the app is no longer allowed
- nothing happens for 60 seconds. Typing, moving the cursor and using the pill or the card count as activity. Waiting
  for a busy server does not.

Typing or moving the cursor after 60 idle seconds starts again.

## The correction card

The card opens above the keyboard. It closes with **Close**, by a touch anywhere outside it, by typing, by choosing
another language, or when no issue is left.

A short vibration confirms each correction, unless vibration for touches is turned off in Android.

Each issue shows the surrounding text with the marked part underlined, LanguageTool's explanation and up to 5
suggestions.

| Button | Effect |
| :-- | :-- |
| a suggestion | Replaces the marked text. The other issues stay. |
| a suggestion with a copy icon | Copies the suggestion. A tick confirms it. |
| **Delete "…"**, **Single space** | Replaces the marked text with nothing or with one space. |
| **Ignore once** | Hides this rule for this exact text until LTAndroid forgets the text. |
| **Add to dictionary** | Adds the word to the [dictionary](settings.md#words). Offered for spelling mistakes only. |
| **Disable rule** | Turns the [rule](settings.md#rules) off in all apps. |
| **Undo** | Takes the last correction back. Only one correction can be undone, and only while the text around it is unchanged. |
| **Only copy in this app** | The option **Copy instead of editing** of the [app](settings.md#apps). |

### Language choices

The top of the card offers **Auto** and up to four languages, in this order: the one chosen for this text, the language
of the app, the language on the Checking page, the preferred regional spellings, and your first language. They are
hidden when there is only one choice.

A tap checks the text again in that language. The choice lasts until LTAndroid forgets the text.

## When corrections can only be copied

| Cause | Extent |
| :-- | :-- |
| **Copy instead of editing** is on for the app. | the app |
| The app reports neither where its text begins nor where the cursor is. | the text field |
| The app ignored a correction. | the text field, until LTAndroid forgets the text |
| A correction may have changed the wrong text. The card then also offers **Copy earlier text**. | the text field, until LTAndroid forgets the text |
| One correction cannot be placed safely, for example because it overlaps the word being typed or would split an emoji. | that correction |

If the text changed since the check, LTAndroid writes nothing and checks again. If the connection to the app breaks
during a correction, no further correction is possible until LTAndroid has read the text again.

[Why corrections are sometimes only offered as a copy](../explanation/why-some-corrections-are-copied.md) gives the
background.
