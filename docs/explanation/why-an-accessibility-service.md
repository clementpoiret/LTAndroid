# Why an accessibility service

Android asks you to think twice before you turn on an accessibility service, and it is right to do so. Such a service
can see and operate other apps. LTAndroid uses one because every other way to help you in the apps you already use falls
short.

## The other ways

**A keyboard** sees everything that you type and could correct it directly. But you would have to give up the keyboard
that you are used to, with its swiping, dictation and languages. LTAndroid wants to add to your keyboard, not replace
it.

**Android's spell checker** works in some apps and not in others. It also has no place for an explanation or for turning
off a rule, and advice on grammar is hard to use without them.

**Selecting text** needs no special access at all, and LTAndroid offers it: choose **Check with LanguageTool** in the
selection menu. But you have to think of it every time. A mistake that you do not suspect stays where it is.

**Marks under the words**, as on a computer, would need the exact position of each letter on the screen. Many apps do
not reveal it, and the marks would lag behind when you scroll. A pill with a number needs no such positions.

An accessibility service remains. Since Android 13 it can do what a keyboard can: read the text around the cursor and
write into the field. Before that, a service could only replace the whole content of a field, which destroys its
formatting, or paste through your clipboard. That is why LTAndroid needs Android 13.

## What you give LTAndroid

When you turn the service on, Android allows more than LTAndroid uses. You cannot check this from the outside, but the
source code is open. LTAndroid

- reads text only in apps that you allow
- uses only the text of the field in which you write. In some apps it has to
  [go through the other elements of the screen](../reference/permissions-and-stored-data.md#accessibility-service) to
  find that field
- asks Android to stop reporting text fields while checking is paused or cannot run
- tells Android that it is not a tool for people with disabilities, so that Android 14 and later hides from it what
  apps mark as sensitive

## What it costs you

**Turning it on is awkward.** Android restricts the switch for apps that do not come from an app store, because harmful
apps ask for the same access. The detour through the app info page is meant to make you stop and think.

**Some phones refuse it.** Android's Advanced Protection keeps accessibility services for verified accessibility tools.
LTAndroid could try to pass as such a tool, but it is not one. It would also see what apps hide from other services.

**Some banking apps object.** They cannot tell a helpful service from a harmful one, so they refuse to run while any
service is on. Pausing makes LTAndroid ask Android for much less, but the service is still listed as on. For some banks,
only turning it off helps.

In all these cases selected text remains, because it needs no service.

## Read on

- [Turn on the accessibility service](../how-to/turn-on-the-accessibility-service.md)
- [Permissions and stored data](../reference/permissions-and-stored-data.md)
- [What LTAndroid does with your text](privacy.md)
