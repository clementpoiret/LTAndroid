# Limits

## Requirements

| What | Limit |
| :-- | :-- |
| Android | 13 or newer |
| Server | LanguageTool Premium or a LanguageTool server of your own. LTAndroid does not check texts by itself. |
| Language of the interface | English |

## Sizes

Characters are counted as UTF-16 units. Many emoji count as two or more.

| What | Limit |
| :-- | :-- |
| Text read while typing | 2,000 characters before and 2,000 after the cursor. A paragraph that is cut off at the edge is left out if possible. |
| Text on the text-selection page | 60,000 characters |
| Suggestions shown for an issue | 5 |
| Answer from the server | 8 MiB |
| Backup file | 16 MiB |

The server can have lower limits of its own. It counts a single line break as two characters, because LTAndroid sends
[every line as a paragraph](server-connection.md#what-a-check-sends).

## Time limits

| | LanguageTool Premium | Own server |
| :-- | :-- | :-- |
| Connecting | 5 seconds | 2 seconds |
| Waiting for data | 10 seconds | 8 seconds |
| The whole request | 15 seconds | 10 seconds |

## See also

- [How long a text is kept](pill-and-card.md#when-ltandroid-forgets-a-text)
- [Retries and pauses when the server fails](server-connection.md#when-the-server-fails)
- [Ranges of the settings](settings.md#automatic-checks)
