# How in-place correction works

When you tap a suggestion, LTAndroid changes a text that belongs to another app. This page explains why that is
delicate, and how LTAndroid avoids damaging the text.

## The problem

LTAndroid has three commands for the focused editor: read the text around the cursor, move the selection, and insert
text in place of the selection. Android offers accessibility services no single command that replaces a word. Between
two commands the user may type, the keyboard may finish a word, or the app may change the text itself. Editors also
carry out commands later than they receive them, and some ignore them.

So LTAndroid never assumes that a correction has worked. It checks before the write that it is about to replace the
right text, and it reads the text again afterwards. If it cannot be sure, it offers the correction for copying instead.

## Finding the position

A correction needs the position of the word in the whole document. LTAndroid sees only a window around the cursor, so it
must know where that window begins.

Native text fields report this. Fields built with Compose and fields on web pages do not, but they report where their
cursor or selection is in the document. LTAndroid then works out the start of the window in one of two ways:

- **Short texts:** LTAndroid asks for 2,000 characters before the cursor. If the editor returns fewer, there are no
  more, so the window starts at the beginning of the field. This is true whatever cursor position was last reported. A
  busy web page may report it late or not at all.
- **Longer texts:** the window shows where the selection is in the text that was read. The difference between this place
  and the reported position is the start of the window.

LTAndroid does neither if another selection is reported during the read, since the report and the text may then not
belong together.

An editor that never reports a cursor gives LTAndroid nothing to go by. All corrections in that field can then only be
copied.

## Before the write

LTAndroid reads the text once more and looks for a reason not to write:

- The word is no longer at its position.
- The edge of the correction would cut a character in half, as with some emoji.
- The text to replace contains an embedded object, such as an image.
- The correction overlaps the word that the keyboard is still composing, but is not exactly that word.

## The write

LTAndroid selects the word, checks the selection, and inserts the replacement.

It selects the word even if it is exactly the one that the keyboard is composing. Inserting text usually replaces the
word being composed, so the selection looks unnecessary. For accessibility services, however, Android ends the
composition first. Without a selection, the correction would land next to the word.

Between selecting and inserting, the word is in danger: the next key press would erase it. Two rules follow from this.
From the moment of the selection the write cannot be cancelled, even if the session ends. And if the editor does not
confirm the selection, LTAndroid puts the cursor back and writes nothing.

The confirmation does not rely on the message that the selection has changed. That message only tells when to look, and
some editors never send it. What counts is the text that LTAndroid then reads back from the editor. While the editor
does not answer or still shows its old state, LTAndroid goes on reading for a while. If the editor shows any other
selection or text, LTAndroid refuses the correction at once.

## Reading the result

After the write LTAndroid reads the text every 50 milliseconds until it shows the correction. It compares everything
that it can see, not just the word, so that text lost or doubled elsewhere is noticed too. If the text has become
something else, that counts only after 250 milliseconds, because editors often need a moment to carry out the change.

Then it puts the cursor back to its place. If the text has become something else, it leaves the cursor alone, because it
no longer knows where the cursor belongs.

Some editors restart their input in response to a write. LTAndroid then reads the result through the new connection.

## Editors that answer late

A wrong answer says something about the text. No answer says nothing, and an answer that shows the old state says
little. Web pages, for example, give either of them while they draw, sometimes for several hundred milliseconds.
LTAndroid therefore waits longer in these cases than after a wrong answer:

- **Before the write**, it waits up to 1 second for the text. After it has selected the word, it waits up to 100
  milliseconds for the message about the selection, and then up to 1 second for a text that shows it. The word is in
  danger during this time, so it must not take longer.
- **After the write**, it waits 1 second if the text still looks unchanged, and 5 seconds if the editor does not answer.
  Android waits 5 seconds too before it calls an app unresponsive. The replacement has been sent by then, so a key press
  can no longer erase the word. A wrong guess would do harm, because it costs the user the undo.

Outside of corrections, a single read may take 200 milliseconds. If the app is busy, LTAndroid repeats it for up to 5
seconds, because nothing else would report the text that it missed.

Reports can get lost too. Android can drop a cursor report from a very busy web page. LTAndroid then notices new text
only with the next keystroke or cursor move.

These limits are constants at the top of `AccessibilityInputBridge.kt`, `SingleFlightReader.kt` and
`DelegatingEditorBridgePort.kt`.

## When something goes wrong

The reaction depends on how much the failure says about the editor.

- **It concerns one correction**, for example because its position is not safe. Only this correction becomes copy-only.
- **The editor ignores writes.** Trying again would be pointless, so the whole session becomes copy-only.
- **The result is unexpected.** The text may be damaged, so LTAndroid stops writing and offers the text from before the
  correction for copying.
- **The connection breaks during the write.** Nobody knows whether the write arrived. LTAndroid allows no other
  correction until it has read the text again, because a second tap could apply the same correction twice.
- **The text has changed meanwhile.** Nothing was written. LTAndroid checks the new text.

Each case has a name in the diagnostics. [Edit outcomes](../reference/diagnostics-output.md#edit-outcomes) lists them.

## After a correction

LTAndroid knows how much longer or shorter the text has become. It moves the remaining issues by that amount and drops
those that overlapped the correction. The other corrections are ready at once, without a new request to the server.

Undo is the same write in the other direction, with the same checks. It goes back one step, and it is offered only while
the corrected word is still at its place. As soon as the user changes the text, the undo is gone.

## Read on

- [Why some corrections are only offered as a copy](why-some-corrections-are-copied.md) looks at the same question from
  the user's side.
- [Why an accessibility service](why-an-accessibility-service.md) explains why older ways to change text were not good
  enough.
- [Architecture](architecture.md) shows where this code sits in the project.
