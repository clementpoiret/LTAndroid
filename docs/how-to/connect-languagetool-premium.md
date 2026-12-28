# Connect LanguageTool Premium

Use your paid LanguageTool account to check your texts.

1. Sign in on [languagetool.org](https://languagetool.org), open your account settings and create an API key. The key is
   not your password.
2. In LTAndroid, open **Backend** and choose **LanguageTool Premium**. During setup, the first page has the same form,
   and its button is **Save and continue** instead of **Save**.
3. Enter the e-mail address or user name of your account and the API key.
4. Close the keyboard and tap **Test connection**. The test sends one fixed example sentence, never your own text.
5. When you read **The connection works**, tap **Save**.

New checks use your account from now on.

## If the test fails

| You read | Do this |
| :-- | :-- |
| **Sign-in was refused** | Check the e-mail address, the key and that your Premium plan is active. |
| **No answer from the server** | Check your internet connection and try again. |
| **The secure connection failed** | Leave this network. Public Wi-Fi login pages and filtering networks can cause this. |

[Connection test results](../reference/server-connection.md#connection-test-results) lists all of them.

## Replace the key

Open **Backend**, enter your e-mail address and the new key, and tap **Save**. LTAndroid never shows saved details
again, so you have to fill in both fields.

## Remove your account from the phone

LTAndroid has no sign-out button. Do one of these:

- Save another server. This erases the details of your account.
- Open Android's app info page for LTAndroid and clear its storage. This also erases your settings, allowed apps and
  dictionary.
