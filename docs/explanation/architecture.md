# Architecture

LTAndroid reads what people type into other apps. Most of its structure follows from that: one part decides whether text
may be read, and one part owns the text while it is in memory. This page explains that structure and the reasons behind
it. For names, versions and tasks, see [Build and scripts](../reference/build-and-scripts.md).

## Two entry points

The accessibility service follows the text field that has the focus. It works by itself, so it needs a strict gate, a
notion of when the text has to be forgotten, and a careful way to write into an editor that belongs to another app.

The text-selection page is simpler. The user selects a text, asks for a check and gets the text back. It uses the same
`CheckPipeline`, the same LanguageTool client and the same correction card. It has no gate, because the user has just
chosen the text by hand. It also works while the service is off or paused, which makes it the way out for apps and
fields that the service leaves alone.

## Modules

```mermaid
graph TD
    app --> transport[lt-transport]
    app --> storage[storage-local]
    app --> bridge[editor-bridge]
    transport --> core[session-core]
    storage --> core
    bridge --> core
    core --> policy[policy-engine]
```

The arrows show who depends on whom, without the indirect dependencies. The test harness is a separate app.

`:policy-engine`, `:session-core` and `:lt-transport` are plain JVM modules. Code that uses Android classes does not
compile there. The rules, the session and the network code can therefore be tested on a computer in virtual time,
without a phone and without waiting for real pauses.

`:session-core` defines what it needs from the outside as interfaces, the ports: a gateway to LanguageTool, an editor to
read and write, a dictionary, app options, settings and a backend configuration. `:lt-transport`, `:storage-local` and
`:editor-bridge` implement them and do not know each other. The storage code, for example, does not depend on the
network code, although both deal with sign-in details.

`AppContainer` in `:app` connects the parts by hand. A framework for dependency injection would do the same with
generated code. That adds a build step and ties the versions of Kotlin, the Android Gradle plugin and the generator to
each other, for only four Android entry points.

## The gate comes first

`InputPolicyEngine` decides whether a field may be read, before any text is read. It denies whenever it is unsure:

- Nothing is allowed until the stored settings have been loaded.
- A field of an unknown kind counts as sensitive.
- A field that Android does not show to the service counts as sensitive, because apps hide sensitive fields this way.
- A field that cannot be inspected counts as sensitive.

The order of its rules is part of the design. The state of LTAndroid comes first, then the app, then what the field says
about itself. The focused element comes last, because only that rule has to call into the other app. The gate never asks
an app that is not allowed anything, and the recorded events never name it. The
[verdicts](../reference/diagnostics-output.md#gate-verdicts) are listed in this order.

The gate runs again whenever a setting changes. If the user pauses checking or no longer allows the app, the open
session ends at once.

## One owner for the text

`SessionController` checks the one field that has the focus. A single coroutine owns all of its changing state. Calls
from outside only add a command to a queue. Reads, checks and edits run beside that coroutine and put their results into
the same queue. A result that no longer fits the state is dropped, so a slow answer never appears next to a newer text.

Everything that the service keeps of the user's words hangs off one `Session` object: the text, the issues, the undo and
the text kept for recovery. Leaving the field, turning the screen off, pausing or a minute without activity drops that
object, and with it every reference to the text. The overlay window that showed the text is removed as well. There is no
list of buffers to clear one by one, and so none to forget. The text-selection page keeps its text in memory in the same
way, until the user closes the page.

This has a limit. Strings in Java and Kotlin cannot be overwritten, so LTAndroid can only let go of them. Garbage
collection reclaims the memory later.

Code outside the session must not hold on to text by accident either. The key that recognises an unchanged text contains
a hash. Recorded failures name only the kind of failure, because the message of an exception may quote what the user
wrote.

A session survives when the editor restarts its input for the same field. Browsers do this after many edits, and users
would otherwise lose their corrections and the undo each time.

## What goes to the server

LTAndroid asks an editor only for the text around the cursor. Some editors return more than that, so the text is cut
again: otherwise a whole document could leave the phone. `WindowTrimmer` then drops incomplete paragraphs at the edges,
so that LanguageTool does not take half a sentence for a whole one.

`MarkupMasker` tells LanguageTool which parts are not prose, such as code, addresses and mentions. This is not a way to
keep them private. The original is still sent, marked as markup, so that the positions in the answer fit the text. In the
same way it turns [every line into a paragraph](../reference/server-connection.md#what-a-check-sends).

The dictionary and ignored issues are applied on the phone, and neither list is sent. Disabled rules are applied there
too, so that turning one off takes effect at once. Their IDs also go to the server with each check.

An own server is often out of reach, for example away from home. After several failures in a row a circuit breaker
therefore stops the requests for a while. A change of network or a tap on **Retry** ends the pause, because either may
mean that the server is back.

## What is stored

Text is not stored, except for words that the user adds to the dictionary. The rest is split by how it is used:

- **Sign-in details** are encrypted with a key that the Android Keystore protects. They are bound to one server and one
  kind of sign-in, so a changed address never receives the old password. LTAndroid refuses a key that is not itself
  protected, which the encryption library would otherwise accept when the Keystore fails.
- **Settings** are one small file, written as a whole.
- **Dictionary, app options and disabled rules** are rows in an SQLite database, so that one new word does not rewrite
  everything. LTAndroid uses SQLite directly, because Room would need generated code.

## The pill and the card

The overlay uses the window type that Android reserves for accessibility services. It needs no permission to draw over
other apps. The window never takes the focus: if it did, the keyboard would close and the editor would end its input.
Android blocks screenshots of it, because it shows what the user wrote.

The card is built with Compose, although the rest of an accessibility service would be lighter without it. In return the
overlay and the text-selection page share one card.

## A service that sleeps

An accessibility service can receive a stream of events about every app. LTAndroid does not subscribe to text or content
events at all. It uses the input method interface for accessibility services, which reports only the focused field.
While checking cannot run, for example during a pause, it gives up even that and sleeps. Changes of windows are reported
only while a session is open, to keep the pill above the keyboard.

## Paths not taken

The pages for users explain most of the alternatives. [Why an accessibility service](why-an-accessibility-service.md)
compares it with a keyboard, Android's spell checker and lines under the words. [What LTAndroid does with your
text](privacy.md) explains why there is no free server, no fallback and no button that allows all apps.

Another alternative was a grammar engine on the phone. Its rules and data would need hundreds of megabytes, in a service
that is always loaded.

## Names that must not change

Android remembers an enabled accessibility service by its application id and class name. If
`LTAndroidAccessibilityService` were renamed or moved, an update would silently turn the service off for every user.
With another application id than `io.github.clementpoiret.ltandroid`, Android would see a different app, which users
would have to install and set up again. The rest of the code can move freely. The class is also exempt from renaming in
minified builds.

## Further reading

- [How in-place correction works](how-in-place-correction-works.md)
- The [original design](../designs/languagetool_android_writing_assistant.md) discusses the alternatives in more depth.
  The code has moved on since, and where the two differ, the code is right.
