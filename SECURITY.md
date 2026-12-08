# Security and privacy

The optional cleaner connects only to 127.0.0.1:5555 and generates its own RSA key in private app storage. It does not contain the developer computer's key. Authorized local ADB has shell privileges. Use debugging on a trusted network and revoke authorizations when no longer needed. Disabling local ADB disables fan cleanup.

Secure-settings permission is optional for basic Home. The included scheduler uses it to choose a screensaver, enable it and set the sleep timeout. Save those settings before granting it.

## Phone companion

The [phone companion](docs/companion.md) is an opt-in web server inside the launcher. Its safeguards:

- **Off by default.** It starts only when you choose Settings → Phone companion → Turn on. The choice is not saved: it is off again after the launcher restarts or the TV reboots.
- **Local network only.** It binds to the TV's private Wi-Fi or Ethernet IPv4 address, never to all interfaces (0.0.0.0), and refuses to start without one. Connections from non-private addresses are refused.
- **Pairing code.** The TV shows a random six-digit code. A phone must enter it to receive a session token. Each code works once; five wrong guesses replace it.
- **Rate limits.** At most 5 pairing attempts per phone address and 12 in total per minute, counted before the code is checked.
- **Session tokens.** 256-bit random tokens, held only in memory on the TV and in the browser tab's session storage. Every API call needs one. Tokens are compared in constant time. At most four phones stay paired; stopping the companion signs out all of them.
- **DNS-rebinding protection.** Requests whose Host header is not exactly the TV's `IP:port`, or whose Origin or Sec-Fetch-Site header points elsewhere, are refused. No CORS headers are sent.
- **Idle shut-off.** The server stops itself after 15 minutes without paired activity.
- **Whitelisted actions only.** List apps, open an app, move or hide/show a tile, and change five existing launcher settings (theme, clock format, clock seconds, temperature unit, screensaver). Package names and setting values must already appear in the launcher's own lists. There is no file access, no shell, no ADB, no text entry and no arbitrary intents.
- **Strict responses.** No caching, no framing, `nosniff`, and a Content-Security-Policy that allows only the page's own script and style by hash.

Limits: traffic is plain HTTP on your LAN. Anyone who can watch that network traffic can read the token. Use it only on a home network you trust, not on public or shared Wi-Fi.

## Network services

Weather requests go to Open-Meteo. Aerial Views and browsers make their own requests. The launcher contains no analytics SDK; Android and vendor firmware can have their own telemetry.

## Reporting

Do not attach private backups or full logs to public issues. Report credential exposure privately through the repository owner's GitHub profile, without posting the credential. This project does not advertise a monitored private security mailbox.
