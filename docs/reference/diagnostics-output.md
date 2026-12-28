# Diagnostics output

LTAndroid describes its state as JSON. The output holds metadata only: no text, no sign-in details and no server
address. All builds provide it.

The Diagnostics page of the app shows the same data in words. The
[report](status-and-diagnostics.md#contents-of-a-report) that this page can share contains the JSON.

## Read it with adb

The accessibility service must be turned on. For a release build:

```sh
adb shell dumpsys activity service \
    io.github.clementpoiret.ltandroid/io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService
```

For another build type, add its suffix to the first part only: `io.github.clementpoiret.ltandroid.debug/…` or
`io.github.clementpoiret.ltandroid.beta/…`.

The service answers the `shell` and `root` users, LTAndroid itself, and apps that hold `android.permission.DUMP`. Any
other caller gets nothing.

## Format

The JSON is one line between two marker lines:

```text
LTANDROID_DIAG_JSON_BEGIN
{"serviceBound":true, …}
LTANDROID_DIAG_JSON_END
```

An example, with line breaks added:

```json
{
  "serviceBound": true,
  "imeFlagActive": true,
  "dormantProfile": false,
  "backendType": "SelfHosted",
  "sessionId": "5f0c7a52-6a0e-4f0b-9d55-0c1f6f1f8a11",
  "fsmState": "READY",
  "lastGateVerdict": "ALLOWED",
  "lastEditOutcome": null,
  "pillRect": { "left": 890, "top": 1240, "right": 1064, "bottom": 1366 },
  "cardRect": null,
  "volatileTextBuffersEmpty": false,
  "lastProcessExitReason": "PACKAGE_UPDATED",
  "recentTraces": [
    {
      "timestampMs": 8123456,
      "sessionId": "5f0c7a52-6a0e-4f0b-9d55-0c1f6f1f8a11",
      "checkId": 1,
      "documentRevision": 1,
      "fromState": "CHECKING",
      "toState": "READY",
      "reasonCode": "CHECK_FINISHED",
      "packageOrSentinel": "com.example.notes",
      "utf16Length": 15,
      "httpStatus": 200,
      "editOutcome": null
    }
  ]
}
```

## Fields

| Field | Meaning |
| :-- | :-- |
| `serviceBound` | `true` while Android is connected to the service |
| `imeFlagActive` | `true` while the service listens for text fields |
| `dormantProfile` | `true` while the service sleeps because checking cannot run |
| `backendType` | `Unconfigured`, `PremiumCloud` or `SelfHosted` |
| `sessionId` | Random identifier of the current session, or `null` without one |
| `fsmState` | [State of the session](#session-states) |
| `lastGateVerdict` | The last [verdict](#gate-verdicts) on a text field, or `null` |
| `lastEditOutcome` | The [outcome](#edit-outcomes) of the last correction or undo, or `null` |
| `pillRect` | Position of the pill in screen pixels, or `null` while it is not shown |
| `cardRect` | Position of the card in screen pixels, or `null` while it is not shown |
| `volatileTextBuffersEmpty` | `true` if there is no session and nothing is shown |
| `lastProcessExitReason` | [Why Android last recorded an end of the process](#process-exit-reasons), or `null` |
| `recentTraces` | The last 100 [events](#events), oldest first |

- The service sleeps while checking is paused, setup is incomplete, the [crash
  guard](status-and-diagnostics.md#crash-guard) has stopped checking, or no app is allowed.
- `lastGateVerdict` and `lastEditOutcome` keep their value after the session has ended.
- `volatileTextBuffersEmpty` does not cover the text-selection page.
- `lastProcessExitReason` is read when the process starts.
- After `scripts/run-adb-smoke.sh replace`, `lastEditOutcome` is the outcome of that command.

## Session states

| State | Meaning |
| :-- | :-- |
| `IDLE` | No text field is open, or its session ended after 60 seconds without activity |
| `EXCLUDED` | The open field is not checked, or the user swiped the pill away |
| `DEBOUNCING` | A session is open and waits for a pause in typing, for more text or for a tap |
| `CHECKING` | A check is running |
| `READY` | The last check has finished |
| `ERROR` | The last check has failed |

## Gate verdicts

The conditions are tested in this order. The first one that is true decides.

| Verdict | Condition |
| :-- | :-- |
| `DENIED_UNCONFIGURED` | No server is ready to use, or the stored settings are not loaded yet |
| `DENIED_CRASH_CIRCUIT_OPEN` | The crash guard has stopped checking |
| `DENIED_PAUSED` | Checking is paused |
| `DENIED_SECURITY_PACKAGE` | The app is LTAndroid, a keyboard or a password manager, or it is a browser that also fills in passwords and the field is not on a web page |
| `DENIED_NOT_ALLOWLISTED` | The app is not allowed, or Android does not name it |
| `DENIED_SENSITIVE_INPUT_TYPE` | The description of the field is not valid |
| `DENIED_NOT_EDITABLE` | The field has no input type |
| `DENIED_SENSITIVE_INPUT_TYPE` | The field is for a password, number, phone number, date, time, web address or e-mail |
| `DENIED_INCOGNITO_IME_FLAG` | The app asks keyboards not to learn from the field |
| `DENIED_NODE_SENSITIVE` | Android marks the field as sensitive, or hides it, or the inspection failed |
| `ALLOWED` | None of the above |

A field of an unknown kind also gets `DENIED_SENSITIVE_INPUT_TYPE`. [What is never checked](what-is-never-checked.md)
describes the same rules for users.

## Edit outcomes

| Outcome | Meaning | Text changed |
| :-- | :-- | :-- |
| `APPLIED_VERIFIED` | The text was read again and shows the correction | yes |
| `STALE_ABORTED` | The expected text is no longer at its position | no |
| `SURROUNDING_TEXT_NULL` | The editor did not return its text in time | no |
| `OFFSET_UNKNOWN_MINUS_ONE` | The position of the text in the document is unknown | no |
| `UNSAFE_BOUNDARY_ABORTED` | The correction would split a character or replace an embedded object | no |
| `SELECTION_NOT_CONFIRMED` | The editor showed another selection or text, or did not show the right selection in time | no |
| `COMPOSING_LOCKED` | The correction overlaps the word that the keyboard is composing, without matching it | no |
| `NO_OP_IGNORED` | The text still looked unchanged when the waiting time was over | no |
| `PARTIAL_OR_OFFSET_MISMATCH` | The text differs from what was expected, or could not be read again | possibly |
| `CONNECTION_LOST` | The field was closed, or the service was disconnected, before the result was known | possibly |

What LTAndroid does after each outcome:

| Outcome | Reaction |
| :-- | :-- |
| `APPLIED_VERIFIED` | Moves the other issues to their new positions and offers **Undo** |
| `STALE_ABORTED` | Drops **Undo**, reads the text again and checks it |
| `SURROUNDING_TEXT_NULL` | Nothing. The correction can be tried again. |
| `OFFSET_UNKNOWN_MINUS_ONE` | Offers only to copy this correction |
| `UNSAFE_BOUNDARY_ABORTED` | Offers only to copy this correction |
| `SELECTION_NOT_CONFIRMED` | Offers only to copy this correction |
| `COMPOSING_LOCKED` | Offers only to copy this correction |
| `NO_OP_IGNORED` | Offers only to copy corrections until the session ends |
| `PARTIAL_OR_OFFSET_MISMATCH` | As `NO_OP_IGNORED`, and offers to copy the text from before the correction |
| `CONNECTION_LOST` | Allows no other correction until the text has been read again |

After an undo with `APPLIED_VERIFIED`, LTAndroid drops all issues and checks the text again.

`OFFSET_UNKNOWN_MINUS_ONE` also appears in the event of a check that found issues in a field without a known position.
No correction was tried then, so `lastEditOutcome` does not change.

## Events

| Field | Meaning |
| :-- | :-- |
| `timestampMs` | Milliseconds since the phone started |
| `sessionId` | The session, or an empty string without one |
| `checkId` | Number of the check within the session, or 0 |
| `documentRevision` | Number of changes to the text within the session, or 0 |
| `fromState`, `toState` | [State](#session-states) before and after the event |
| `reasonCode` | [What happened](#reason-codes) |
| `packageOrSentinel` | The app, or a placeholder if it must not be named |
| `utf16Length` | Length of the text that was read, in UTF-16 code units, or 0 |
| `httpStatus` | Answer of the server, or `null` |
| `editOutcome` | [Outcome](#edit-outcomes) of a correction, or `null` |

`httpStatus` is set for 200, 429 and for errors with the reason code `SERVER_ERROR`. The codes 401, 403 and 413 appear
only as a reason code.

| Placeholder | Verdict on the field |
| :-- | :-- |
| `<non-allowlisted>` | `DENIED_NOT_ALLOWLISTED` |
| `<security-pkg>` | `DENIED_SECURITY_PACKAGE` |
| `<incognito>` | `DENIED_INCOGNITO_IME_FLAG` |
| `<sensitive-field>` | `DENIED_SENSITIVE_INPUT_TYPE`, `DENIED_NODE_SENSITIVE` |
| `<denied-state>` | every other verdict that begins with `DENIED_` |

## Reason codes

The code of an event is a [gate verdict](#gate-verdicts) or one of these:

| Code | Event |
| :-- | :-- |
| `NODE_CHECK_FAILED` | The focused field could not be inspected, and counts as sensitive |
| `INPUT_SWITCHED` | Another field was opened |
| `FINISH_INPUT` | The field was left, or the service went to sleep |
| `SCREEN_OFF` | The screen was turned off |
| `SERVICE_UNBOUND` | Android disconnected the service |
| `DISMISSED` | The user swiped the pill away |
| `IDLE_TIMEOUT` | The session ended after 60 seconds without activity |
| `READ_UNAVAILABLE` | The app did not return its text |
| `READ_FAILED` | Reading the text failed |
| `TEXT_CHANGED` | The text changed |
| `WINDOW_SLID` | The cursor moved, and other text is now within reach |
| `TEXT_TOO_SHORT` | The text is too short to be checked |
| `CHECK_STARTED` | A check started |
| `CHECK_FINISHED` | The server answered |
| `CHECK_REUSED` | The last result was used again, without a request |
| `CHECK_FAILED` | The check failed inside LTAndroid |
| `RATE_LIMITED` | HTTP 429 |
| `AUTH_FAILED` | HTTP 401 or 403, or no sign-in details |
| `SERVER_ERROR` | Another HTTP error |
| `DNS_FAILURE` | The name of the server was not found |
| `CONNECT_TIMEOUT` | The server did not answer, or the connection broke |
| `CIRCUIT_OPEN` | No request was sent, because the user's own server failed several times in a row |
| `TLS_ERROR` | The secure connection failed |
| `REDIRECT_BLOCKED` | The server answered with a redirect |
| `MALFORMED_BODY` | The answer was not that of a LanguageTool server |
| `PAYLOAD_TOO_LARGE` | The text was too long to be sent, or HTTP 413 |
| `EDIT_FINISHED` | A correction or an undo ended. `editOutcome` tells how. |
| `EDIT_FAILED` | A correction or an undo failed inside LTAndroid |
| `UNDO_APPLIED` | A correction was undone |
| `COMMAND_FAILED` | An action failed inside LTAndroid |
| `SAVE_FAILED` | A choice of the user could not be saved |

`TEXT_CHANGED` and `WINDOW_SLID` are recorded only when they start the wait for a pause in typing, not for each key.

## Process exit reasons

The names are those of Android's
[`ApplicationExitInfo`](https://developer.android.com/reference/android/app/ApplicationExitInfo), without the prefix
`REASON_`: `EXIT_SELF`, `SIGNALED`, `LOW_MEMORY`, `CRASH`, `CRASH_NATIVE`, `ANR`, `INITIALIZATION_FAILURE`,
`PERMISSION_CHANGE`, `EXCESSIVE_RESOURCE_USAGE`, `USER_REQUESTED`, `USER_STOPPED`, `DEPENDENCY_DIED`, `OTHER`,
`FREEZER`, `PACKAGE_STATE_CHANGE` and `PACKAGE_UPDATED`. Any other reason is `UNKNOWN`.
