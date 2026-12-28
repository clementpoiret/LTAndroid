# Simulate server failures

This guide makes LTAndroid meet a server that is overloaded, rejects your sign-in details, or does not answer. You need
an attached [phone](test-on-a-phone.md#connect-the-phone) or emulator on which LTAndroid already checks text in at least
one app.

## Put a fake server in place

1. Make port 18080 of your computer reachable from the phone as `127.0.0.1`:

   ```sh
   adb reverse tcp:18080 tcp:18080
   ```

   Run this again whenever the phone was disconnected.

2. In LTAndroid, open **Backend**, choose **My own server**, enter `http://127.0.0.1:18080`, leave **Sign-in** at
   **None** and tap **Save**. This replaces your usual server and erases its saved sign-in details, so have them at hand
   for later.

3. Start one of the servers below. The commands use the `nc` of OpenBSD, which `devenv shell` provides. With GNU netcat,
   write `nc -l -p 18080`.

4. In an app that you allowed, type `I know teh way.` and wait.

## Too many requests

```sh
while true; do
    printf 'HTTP/1.1 429 Too Many Requests\r\nRetry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n' |
        nc -l 18080
done
```

The pill shows a clock and **Retry**. After 30 seconds LTAndroid checks again by itself, and this server refuses again.
Do not type while you wait, because typing cancels the wait and starts a new check. After a minute without typing the
pill disappears. Type something to bring it back.

## Rejected sign-in details

```sh
while true; do
    printf 'HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n' | nc -l 18080
done
```

The pill shows a lock and **Sign in**. A tap opens the Backend page.

## Unreachable server

Stop the server, or remove the connection:

```sh
adb reverse --remove tcp:18080
```

The pill shows the offline icon and **Retry**. After three failures in a row, LTAndroid pauses its requests, for 30
seconds at first and longer each time. [When the server fails](../reference/server-connection.md#when-the-server-fails)
lists the pauses.

To see the pause, cause the three failures by typing. A tap on **Retry** and a change of network both end the pause and
start the count again. During the pause a check fails at once, and **Recent activity** on the Diagnostics page shows
**Circuit open**.

After a change of network, the next check still waits until you type or tap.

## Check that LTAndroid recovers

1. Start a real LanguageTool server on port 18080 of your computer, and run the `adb reverse` command again if you
   removed the connection.
2. Tap **Retry**. If the pill has disappeared, type something to bring it back. The pill shows the number of issues.
3. When you are done, run `adb reverse --remove tcp:18080` and enter your usual server on the Backend page.
