# Server connection

## The two kinds of server

| | LanguageTool Premium | My own server |
| :-- | :-- | :-- |
| Address | `https://api.languagetoolplus.com`, fixed | entered by you |
| Encryption | HTTPS only | HTTPS or unencrypted HTTP |
| Trusted certificate authorities | those of Android | those of Android and those installed by you |
| Sign-in | user name and API key, as fields of the request | an HTTP header, or none |
| Pauses after repeated failures | no | [yes](#when-the-server-fails) |

LTAndroid uses only the server that is saved. It never switches to the other kind, and it does not follow redirects.

## Server address

- The address starts with `http://` or `https://`, followed by a host name or IP address. IPv6 addresses stand in square
  brackets.
- A port and a path are allowed.
- LTAndroid adds `/v2/check` itself. If the address already ends in `/`, `/v2` or `/v2/check`, that part is removed.
- An address with a user name, a password, `?` or `#` is refused.

| You enter | LTAndroid calls |
| :-- | :-- |
| `https://lt.example.org` | `https://lt.example.org/v2/check` |
| `https://lt.example.org/v2/` | `https://lt.example.org/v2/check` |
| `http://192.168.1.10:8081` | `http://192.168.1.10:8081/v2/check` |
| `https://host.example.org/languagetool` | `https://host.example.org/languagetool/v2/check` |

## Sign-in

| Kind | Fields | Sent as |
| :-- | :-- | :-- |
| **None** (default) | | nothing |
| **User name and password** | **User name**, **Password** | `Authorization: Basic …`, encoded as UTF-8 |
| **Access token (Bearer)** | **Access token**, without the word "Bearer" | `Authorization: Bearer …` |
| **Custom header** | **Header name**, **Header value** | the header as entered |

Tokens and header values can contain only unaccented letters, digits, punctuation and spaces. A header name cannot
contain a space or a colon.

## What a check sends

Each check is a `POST` request to `/v2/check` with these fields:

| Field | Content |
| :-- | :-- |
| `text` or `data` | the text. `data` is used if the text has several lines or parts that are marked as markup. |
| `language` | the language, or `auto` |
| `preferredVariants` | the preferred regional spellings, only with `auto` |
| `motherTongue` | your first language, if set |
| `disabledRules` | the rules that you turned off |
| `disabledCategories` | `CASING`, only for an app with **Casual chat** |
| `username`, `apiKey` | sign-in details, only for LanguageTool Premium |

The name of the app and your dictionary are not sent.

Code, link targets, web addresses, `@mentions` and `#channels` are marked as markup, so that LanguageTool does not check
them. They are still sent.

Every line counts as a paragraph of its own. After a single line break, LanguageTool Premium often suggests the first
word of the line twice. This has the following effects:

- A mistake that spans two lines is not found.
- LanguageTool can ask for a capital letter at the start of any line.
- No correction removes a line break.

A text that has been checked is not sent again unchanged until LTAndroid
[forgets it](pill-and-card.md#when-ltandroid-forgets-a-text), unless the server, the language or the disabled rules
changed.

## Connection test results

**Test connection** sends the sentence "This is a tset." as American English.

| Result | Cause |
| :-- | :-- |
| **The connection works** | The server gave a valid answer. The version of LanguageTool and the response time are shown. |
| **Server not found** | No server with this name is known. The address has a typing mistake, or the name works only at home or in a VPN. |
| **No answer from the server** | The server refused the connection, did not answer in [time](limits.md#time-limits), or broke off. |
| **The secure connection failed** | The phone does not trust the certificate, or the server does not offer HTTPS at this address. |
| **The server points somewhere else** | The server answered with a redirect (HTTP 3xx). |
| **Sign-in was refused** | HTTP 401 or 403. |
| **The server reported a problem** | Another HTTP error. 404 means that there is no LanguageTool at this path. 429 means too many requests. |
| **This is not a LanguageTool server** | Something else answered, for example a login page. |

## When the server fails

| Event | LTAndroid |
| :-- | :-- |
| HTTP 429 | Waits as long as the server asks, but between 1 second and 5 minutes. Without such a request it waits 60 seconds. Then it tries again by itself, unless it has forgotten the text by then. |
| Own server fails 3 times in a row | Sends nothing for 30 seconds, then for 60 seconds, 2 minutes, 5 minutes and at most 15 minutes. One request is allowed after each pause. |
| Any other error | Waits for you to type or tap. |

A failure in the second row is a request that gets no complete answer, for example because the server is not found, its
certificate is not trusted or the connection breaks, or HTTP 502, 503 or 504. Any other answer ends the count. The pause
ends early when you tap **Retry**, open the text-selection page or save another server, or when the network changes
while the service runs.

The wait after HTTP 429 also ends when you type. It does not keep a text from being
[forgotten](pill-and-card.md#when-ltandroid-forgets-a-text) in the meantime.
