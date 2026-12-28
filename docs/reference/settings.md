# Settings

LTAndroid has five pages, reached from the bar at the bottom: **Backend**, **Apps**, **Checking**, **Dictionary** and
**Diagnostics**. Diagnostics is described in [Status, tile and diagnostics](status-and-diagnostics.md). While no server
is saved, the app opens with the setup instead.

## Setup

The setup has four pages. **Skip to Settings** leaves it at any time. **Re-run Setup Wizard** in Diagnostics opens it
again.

| Page | Content | Button |
| :-- | :-- | :-- |
| **Choose who checks your text** | The form of the Backend page. **Import Backup** opens the [backup](#backup) and is shown only while no server is saved. | **Save and continue**, or **Continue** if nothing changed |
| **Choose your apps** | The list of the Apps page. | **Continue**, also with no app allowed |
| **Turn on the writing assistant** | State of the accessibility service and instructions while it is off. | **Do this later** while it is off, **Continue** once it is on |
| **Keep it running** | State of Android's battery optimisation for LTAndroid. | **Finish**, which opens Diagnostics |

The button is hidden while the keyboard is open.

## Backend

Exactly one server is in use at a time. Saving another one replaces it together with its sign-in details.

| Choice | Fields |
| :-- | :-- |
| **LanguageTool Premium** | **E-mail or username**, **API key** |
| **My own server** | **Server address**, **Sign-in** and the fields of the chosen [kind of sign-in](server-connection.md#sign-in) |

- **Test connection** sends one example sentence and shows a [result](server-connection.md#connection-test-results).
  Saving does not require a test.
- **Save** stores the form. Missing or wrong entries are marked only after **Test connection** or **Save** is tapped.
- Saved sign-in details are never shown. Empty fields keep them. A changed server address or kind of sign-in requires
  them again.

The card at the top shows the state:

| Title | Meaning |
| :-- | :-- |
| **LanguageTool Premium is set up**, **Your server is set up** | Checks can run. |
| **Nothing is set up yet** | No server is saved. |
| **Sign-in details are missing** | A server is saved without the details it needs, for example after an import. |
| **Enter your sign-in details again** | The saved details could not be decrypted and were erased. |

## Apps

The page lists the apps that have an icon in the launcher. Allowed apps come first, then all others in alphabetical
order. Every app is off by default, also one that is installed later. An app that was allowed when you uninstalled it,
or that an imported backup allows, is on as soon as it is installed.

An app cannot be allowed if it is LTAndroid itself, a keyboard or a password manager. A web browser can be allowed even if
it also fills in passwords for other apps, but then only text on web pages is checked. An allowed app that is not installed or has no icon stays in the list with the
note "Not installed on this phone, or it has no app icon."

The gear icon of an allowed app opens its options:

| Option | Default | Effect |
| :-- | :-- | :-- |
| **Copy instead of editing** | off | LTAndroid never changes text in this app. The card copies corrections. The card shows the same option as **Only copy in this app**. |
| **Casual chat** | off | LanguageTool's `CASING` category is turned off, so missing capital letters are not marked. |
| **Language** | **Same as in Checking** | The language used in this app: a fixed one or **Detect automatically**. |

The options apply to checks while typing. They do not apply to the [text-selection page](text-selection-page.md).

## Checking

### When to check

| Choice | Effect |
| :-- | :-- |
| **While I type** (default) | Text is checked shortly after typing pauses. |
| **Only when I tap** | Nothing is sent until the pill is tapped. |

### Language

| Setting | Default | Values | Effect |
| :-- | :-- | :-- | :-- |
| **Language of your texts** | **Detect automatically** | a [listed language](#languages) or any language code | The language of all checks unless something more specific is set. |
| **Preferred regional spelling** | English (United States) | one [variant](#languages) per language, or none | The variant used when LanguageTool detects that language. Has no effect with a fixed language. |
| **Your first language** | **Not set** | a listed language or any language code | LanguageTool also marks words that look alike in two languages but differ in meaning. |

The language chosen in the correction card comes first, then the language of the app, then **Language of your texts**.

### Automatic checks

The two pauses are greyed out with **Only when I tap**.

| Setting | Default | Range | Effect |
| :-- | :-- | :-- | :-- |
| **Pause after a finished word** | 600 ms | 1 ms or more | Wait after a full stop, question mark, exclamation mark, comma, space or new line. |
| **Pause in the middle of a word** | 1200 ms | 1 ms or more | Wait in every other case, also while the keyboard is still composing the word. |
| **Shortest text to check** | 5 characters | 0 or more | Shorter texts are skipped. Spaces do not count. 0 checks any text that is not empty. |

**Shortest text to check** also counts with **Only when I tap**: the pill does not offer a check for a shorter text.

### Languages

The app shows languages by name, in the language of the phone. It lists the languages with these codes: ar, ast-ES,
be-BY, br-FR, ca-ES, ca-ES-valencia, da-DK, de-AT, de-CH, de-DE, el-GR, en-AU, en-CA, en-GB, en-NZ, en-US, en-ZA, eo,
es, es-AR, fa, fr, fr-BE, fr-CA, fr-CH, ga-IE, gl-ES, it, ja-JP, km-KH, nl, nl-BE, pl-PL, pt-AO, pt-BR, pt-MZ, pt-PT,
ro-RO, ru-RU, sk-SK, sl-SI, sv, ta-IN, tl-PH, uk-UA, zh-CN. Another code can be typed into the search field and is
offered as **Use the code "xx-YY"**. The server decides whether it knows the language.

The regional variants have the codes ca-ES, ca-ES-valencia, de-AT, de-CH, de-DE, en-AU, en-CA, en-GB, en-NZ, en-US,
en-ZA, es-AR, fr-BE, fr-CA, fr-CH, nl-BE, pt-AO, pt-BR, pt-MZ and pt-PT.

## Dictionary

### Words

Words in this list are never marked as spelling mistakes. They do not hide other kinds of issues.

- **Find or add a word** searches the list and offers to add the word.
- **Only with exactly these capital letters** is off by default. Without it, any capitalisation counts.
- A word counts in every language.
- Straight and curly apostrophes count as the same character.
- Removing a word offers **Undo** for a moment.

### Rules

This list holds the rules that were turned off with **Disable rule** in a correction, named by LanguageTool's rule ID.
**Enable** turns a rule on again. Rules are turned off for all apps. "Disabled in" followed by an app name appears only
if an imported backup contains such an entry.

### Backup

**Export** writes a file named `ltandroid-backup-` followed by the date and `.json` to a place of your choice. **Choose
a file** imports one. The file is plain text.

| In the file | Not in the file |
| :-- | :-- |
| Kind of server, server address, kind of sign-in | API key, user names, passwords, tokens, header name and value |
| All settings of the Checking page | Checked text |
| Position of the pill | |
| Every app that was ever allowed, with its options | |
| Dictionary and disabled rules, with the time of each entry | |
| State of the pause and the crash guard, which an import ignores | |

An import replaces the current data and does not merge.

- Sign-in details on the phone are kept only if the server address and the kind of sign-in are the same.
- Checking is not paused after an import.
- If an import fails, the previous state is kept.
- A file from a version of LTAndroid with another backup format is refused.
