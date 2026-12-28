# What LTAndroid does with your text

A writing assistant sees what you write. That makes two questions important: where does the text go, and what stays
behind?

## Where your text goes

LTAndroid has no server of its own. Your text goes to the one server that you choose, and to nobody else. With Premium,
that is LanguageTool, the company, and its privacy policy applies. With your own server, it is you or whoever runs that
server for you.

There is no fallback. If your server does not answer, LTAndroid reports that and sends the text nowhere else. A quiet
switch to another server would be convenient, but it would break the one promise that matters here. For the same reason
LTAndroid does not follow redirects.

LTAndroid does not offer LanguageTool's free public server. Its limits apply to each internet address, and phones on a
mobile network often share one, so you could be blocked because of strangers. Its rules also exclude automated requests.

There is no telemetry, no analytics and no crash reporting. When something goes wrong, you can look at a report, and
only you decide whether to share it.

## Why you choose each app

Android can tell an app that a field holds a password. It cannot tell which apps are banks, health services or diaries.
A list of apps to avoid would always have gaps, and a newly installed app would be checked before you had thought about
it. LTAndroid therefore works the other way round. It checks nothing until you allow an app, and it has no button to
allow all of them.

Inside an allowed app, some fields still stay off limits: fields that the app marks as a password, a number or private,
and others. You cannot override this. An exception for one field would be one mistaken tap away from a leak. LTAndroid
depends on these marks: if an app describes a field for a secret as normal text, LTAndroid checks it.

On web pages, the page decides how a field is marked. Many shops ask for a card number or a one-time code in an ordinary
text field, so in a browser that you allow, LTAndroid can send them to your server. Pause checking before you pay, or do
not allow the browser.

Where it can, LTAndroid leans to the safe side. If it cannot see a field properly, it assumes that the field is
sensitive, because Android hides sensitive fields in just this way. The price is that a few harmless fields are skipped
too. [What is never checked](../reference/what-is-never-checked.md) lists the rules.

## Why selected text is different

None of these rules apply to text that you select and send with **Check with LanguageTool**. While you type, LTAndroid
acts on its own and needs limits. When you select a text and choose the menu entry, you have made the decision yourself,
for this text and at this moment. That is why it also works in a private field, and why nothing protects you there from
selecting a password.

## What "in memory only" means

LTAndroid does not write the text that it checks to storage. The only exception is a word that you add to the
dictionary. The text, the issues and the undo step live in memory and are dropped together as soon as you leave the
field. The text-selection page keeps its text until you close the page.

There is a limit to this promise. An app on Android cannot erase a piece of text from memory at will. It can only let go
of it, and Android clears the memory some time later. In between, the text is out of LTAndroid's reach but may still
exist. Other apps cannot read that memory on a normal phone. On a phone with a compromised system, they could.

Some things are outside LTAndroid's control:

- **The server.** Whether your texts are logged there depends on its settings and its owner.
- **The clipboard.** What you copy stays there until something replaces it or Android clears it.
- **The network.** With an `http://` address, everyone along the way can read your text.
- **Marked parts.** Web addresses, mentions and code are sent as well. They are only marked so that LanguageTool does
  not check them.

## What is kept, and why

LTAndroid keeps your settings, dictionary and disabled rules on the phone, because it would be of little use without
them. Your language settings and the IDs of the disabled rules also go to your server with each check. The sign-in
details are the most valuable part. They are encrypted with a key that Android guards, they are never shown again, and
they are left out of every backup.

A backup file contains the rest as plain text. This lets you read what you export. It also means that your words, your
apps and the address of your server are open to whoever gets the file.

[Permissions and stored data](../reference/permissions-and-stored-data.md) has the complete list.
