# Why some corrections are only offered as a copy

Usually you tap a suggestion and the text changes. Sometimes the button has a copy icon instead, and you have to paste
the correction yourself. LTAndroid does this when it cannot be sure that a correction would land in the right place.

## A correction is written blind

LTAndroid does not own the text field. It belongs to another app, your keyboard writes into it as well, and all of them
act at the same time. LTAndroid can ask what the text around the cursor is and can ask for a change. The other app
decides what it does with that request.

Between the check and your tap, the text may have moved. An app may also accept a change and apply it somewhere else, or
report success and do nothing. A wrong replacement in the middle of a message is easy to miss, and you may already have
sent it. LTAndroid treats this as worse than the extra effort of pasting.

So it looks before it writes and again afterwards. It checks that the mistake is still where it was, marks exactly this
part, writes the correction and reads the text back. If the result is not what it should be, LTAndroid stops trusting
the field.

## What can get in the way

**The position is unknown.** Some apps do not say which part of the text they show to LTAndroid. LTAndroid can usually
work it out, with the help of the cursor that the app reports. If an app never reports a cursor either, LTAndroid knows
what is wrong but not where, and offers a copy from the start.

**The field ignores the change.** Some editors keep their own copy of the text and do not react to changes from outside.
LTAndroid notices when it reads the text back, and offers copies from then on.

**One correction is delicate.** It may overlap the word that your keyboard is still composing, or it may touch an emoji
that must not be split. Only this correction becomes a copy. The others work as before.

**Something went wrong.** If the text looks different from what LTAndroid expected, it cannot repair the damage safely,
because it no longer knows what belongs where. It then offers you the text around the cursor as it was before the
correction, up to 4,000 characters, so that you can put it right yourself.

This judgement lasts only until you leave the field. An app may work better in its next field, or after an update, so
LTAndroid tries again each time.

## When you know better

LTAndroid cannot recognise every misbehaving app. If corrections in an app land in the wrong place, you can tell it to
copy always. You find the switch in the card and in the [options of the app](../how-to/choose-apps.md).

[Pill and correction card](../reference/pill-and-card.md#when-corrections-can-only-be-copied) lists all cases, and
[How in-place correction works](how-in-place-correction-works.md) follows a correction through the code.
