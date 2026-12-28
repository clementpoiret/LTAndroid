# Connect your own server

Use a LanguageTool server that you, or someone you trust, runs. To set one up, follow LanguageTool's own guide
[Embedded HTTP server](https://dev.languagetool.org/http-server).

## Check that your phone reaches the server

Open this address in your phone's browser, with the address of your server in place of `https://lt.example.org`. A
server without a certificate has an address with `http://` and usually a port, such as `http://192.168.1.10:8081`.

```text
https://lt.example.org/v2/check?language=en-US&text=my+text
```

A LanguageTool server answers with a page of raw data that mentions `LanguageTool`. If nothing answers:

- LanguageTool's own server only answers its own computer until you start it with `--public`.
- A server at home or in a VPN is only reachable from that network. Connect to it first.

## Connect it

1. In LTAndroid, open **Backend** and choose **My own server**. During setup, the first page has the same form, and its
   button is **Save and continue** instead of **Save**.
2. Enter the **Server address**, for example `https://lt.example.org`. Include the port and the path if there are any,
   for example `https://host.example.org:8443/languagetool`.
3. Under **Sign-in**, choose what your server or reverse proxy expects, and fill in the fields. LanguageTool itself asks
   for no sign-in, so **None** is right unless you added one.
4. Close the keyboard and tap **Test connection**.
5. When you read **The connection works**, tap **Save**.

If the test fails, LTAndroid tells you what to check. All results are listed under
[Connection test results](../reference/server-connection.md#connection-test-results). The page also has the exact
[rules for addresses](../reference/server-connection.md#server-address) and
[kinds of sign-in](../reference/server-connection.md#sign-in).

## Use your own certificate authority

If your server's certificate comes from your own certificate authority, install the certificate of that authority on
your phone first. The option is in Android's security settings, usually under encryption and credentials.

## Avoid an unencrypted connection

An address that starts with `http://` works, but LTAndroid warns you: **This connection is not encrypted**. Take the
warning seriously:

- Everyone who can listen on the network can read your texts and your sign-in details.
- A home address such as `http://192.168.1.10:8081` exists in many networks. On another Wi-Fi network with the same
  address range, your text can reach a stranger's device.

Do one of these instead:

- Put a reverse proxy with a certificate in front of the server and enter its `https://` address.
- Reach the server through a VPN such as Tailscale or WireGuard, and enter its VPN address.
