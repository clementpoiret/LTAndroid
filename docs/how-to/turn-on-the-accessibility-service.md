# Turn on the accessibility service

LTAndroid can only show corrections while you type if its accessibility service is on. Android restricts this switch for
apps that do not come from an app store, so turning it on usually takes two tries.

## Turn it on

1. In LTAndroid, open **Diagnostics** and tap **Open System Accessibility Settings**. During setup, the page **Turn on
   the writing assistant** has the same button.
2. Choose **LTAndroid writing assistant** and try to turn it on. On some phones it is listed under the installed or
   downloaded apps.
   - If Android asks you to confirm, do so. The service is on, and you can skip the rest.
   - If Android shows a **Restricted setting** message, close it. This refused try is needed: it makes the next option
     appear.
3. Allow the restricted setting:
   - **Android 13:** open the phone's **Settings**, then **Apps**, then **LTAndroid**. Tap ⋮ in the top corner and
     choose **Allow restricted settings**.
   - **Android 14 and later:** do the same, then confirm with your PIN or fingerprint.
4. Go back to LTAndroid, tap **Open System Accessibility Settings** again and turn **LTAndroid writing assistant** on.
5. Open **Diagnostics** in LTAndroid. The top of the page now says **Checking is on**, or names what is still missing.

Google describes the restricted setting on its help page
[Learn about restricted settings](https://support.google.com/android/answer/12623953).

## If it does not work

- **"Allow restricted settings" is missing.** Try to turn the service on first (point 2). The option appears only after
  a refused try.
- **Android lists the service as on, but LTAndroid says that it is off or not running.** Turn it off and on again.
- **Your phone uses Advanced Protection.** Android's
  [Advanced Protection](https://support.google.com/android/answer/16339980) limits accessibility services to verified
  accessibility tools, and LTAndroid is not one. Android turns the service off as soon as Advanced Protection is on, and
  you cannot exempt a single app. Advanced Protection also blocks installing and updating apps from outside an app
  store. You can still [check selected text](check-selected-text.md) with an LTAndroid that is already installed.

## Keep it on

If corrections stop appearing after a while, your phone may be stopping LTAndroid to save battery.

1. In **Diagnostics**, tap **Re-run Setup Wizard** and go to its last page, **Keep it running**.
2. Tap **Open battery settings**. Android shows a list of all apps.
3. Choose LTAndroid and select **Unrestricted** or **Don’t optimise**.

## Turn it off

Turn **LTAndroid writing assistant** off in Android's accessibility settings. To stop checking for a while without
turning the service off, [pause checking](pause-checking.md) instead.
