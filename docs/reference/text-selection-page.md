# Text-selection page

The page opens with **Check with LanguageTool** in Android's text-selection menu and starts a check at once. It does not
open for a selection without visible characters.

## What applies

| Applies | Does not apply |
| :-- | :-- |
| The saved server and its sign-in details | The list of allowed apps |
| Language settings of the Checking page | Options of an app |
| Dictionary | The pause and the crash guard |
| Rules turned off in all apps | The state of the accessibility service |
| | The [rules for fields that are never checked](what-is-never-checked.md) |

## Draft and buttons

The top of the page shows the selected text as a draft with the issues underlined. Suggestions change the draft only.

| Button | Shown | Effect |
| :-- | :-- | :-- |
| **Replace** | Usable once the draft has changed | Puts the draft in place of the selection. |
| **Copy corrected text** | Instead of **Replace** if the other app does not accept changes | Copies the draft. |
| **Done** | If no issue is left and nothing changed | Closes the page. |
| **Close** | Always | Closes the page and discards the draft. |

A touch outside the page and Android's Back also discard the draft. The issues, the language choices and **Undo** work
as in the [correction card](pill-and-card.md#the-correction-card). There is no **Only copy in this app**.

## Messages

| Title | Cause | Buttons besides **Close** |
| :-- | :-- | :-- |
| **Checking your text…** | The check is running. | |
| **Set up LanguageTool first** | No server is saved, or its sign-in details are missing. | **Set up**. The check starts by itself afterwards. |
| **Sign in again** | The saved sign-in details could not be decrypted. | **Set up** |
| **This text is too long** | The text exceeds the [limit](limits.md), and nothing was sent. Or the server refused its length. | **Try again** in the second case |
| **LanguageTool cannot be reached** | No connection. | **Try again** |
| **Too many checks in a short time** | The server asked for a pause (HTTP 429). | **Try again** |
| **Your sign-in details were not accepted** | HTTP 401 or 403. | **Open settings**, **Try again** |
| **No secure connection** | There is a problem with the server's certificate. The text was not sent. | **Open settings**, **Try again** |
| **Unexpected answer** | A redirect, or an answer that is not from LanguageTool. | **Open settings**, **Try again** |
| **LanguageTool has a problem** | Another HTTP error. | **Try again** |

If the draft has already changed, **Replace** or **Copy corrected text** is offered as well. The page never retries by
itself.
