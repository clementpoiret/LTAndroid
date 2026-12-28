# Status, tile and diagnostics

## Status

The card at the top of the Diagnostics page and the Quick Settings tile **LanguageTool checks** show whether checking
runs. If several reasons apply, the first one in this table is shown.

| Card in Diagnostics | Tile | Button in Diagnostics | Tap on the tile |
| :-- | :-- | :-- | :-- |
| **Checking is paused** | **Paused** | **Resume checking** | resumes |
| **Setup is not finished** | **Setup required** | **Open backend settings** | nothing |
| **Checking stopped after several crashes** | **Crash guard** | **Start checking again** | nothing |
| **The accessibility service is off** | **Service off** | **Open System Accessibility Settings** | nothing |
| **No app is allowed** | **Active** | **Choose apps** | pauses |
| **Checking is on** | **Active** | **Pause checking** | pauses |

The card about crashes also appears in addition to the first two.

A long press on the tile opens Diagnostics, or the setup while no server is saved.

## Pause

The pause has no time limit and outlasts a restart of the phone. While paused, the accessibility service stays on, but
Android no longer tells it about text fields. The pause does not affect the
[text-selection page](text-selection-page.md).

## Crash guard

When LTAndroid crashes or stops responding 3 times within 60 seconds, checking stays off from the next start of the app
until **Start checking again** is tapped. The text-selection page keeps working.

## Diagnostics page

| Section | Content |
| :-- | :-- |
| **Last text field** | Whether the last text field could be checked, or the [reason](what-is-never-checked.md) why not. |
| **Service and setup** | Buttons for Android's accessibility settings and for the setup. |
| **Last time LTAndroid stopped** | Android's reason for the last end of the app, in words. |
| **Share a report** | **Preview report** shows the report, and **Share** passes it to an app of your choice. |
| **Recent activity** | The last 100 events, newest first. They are kept in memory only and are gone when the app ends. |

An event names the app only if the app is allowed. It gives the length of a text, never the text.

## Contents of a report

- Version of LTAndroid
- Android API level, maker and model of the phone
- Version of Android System WebView, package name of the keyboard
- Kind of server, without its address
- State of the service and of the last text field
- Recent activity, which names allowed apps

A report contains no text, no sign-in details and no server address. LTAndroid sends no report by itself.
[Diagnostics output](diagnostics-output.md) describes the technical part of the report field by field.
