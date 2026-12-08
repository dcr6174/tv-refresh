# Phone companion

Control TV Refresh from your phone's browser while both are on the same home Wi-Fi. No app to install, no account, no cloud. It is **off by default** and turns itself off again when you stop using it.

> Status: new and not yet tested on TV hardware. The server, pairing and page have automated checks and a desktop-browser run; please report how it behaves on your TV.

## What you can do from the phone

| Area | Actions |
| --- | --- |
| Favorites dock | See the five favorites in order, open one on the TV, move it left or right, hide it. |
| All apps | Search, open an app on the TV, add it to favorites (it takes the last dock slot), hide it. |
| Hidden apps | Show a hidden app again. |
| Settings | Theme and wallpaper (Auto, colors, festivals), clock format, clock seconds, temperature unit, screensaver. |

Typing text on the TV, files, Android settings and anything outside this list are not available, by design.

## Turn it on and pair

1. Put the TV and your phone on the same Wi-Fi. A wired TV on the same home network also works.
2. On the TV, open the sidebar, then **Settings → Phone companion → Turn on**.
3. The panel shows a six-digit **code** and an address such as `http://192.168.1.20:8765/`.
4. On the phone, type that address into the browser. Include `http://` and the port.
5. Enter the code and select **Pair**. The TV shows *Phone paired*.

Each code works once. To pair a second phone, open **Settings → Phone companion** again; the panel shows the next code.

## Turn it off

- **Settings → Phone companion → Turn off** stops it immediately and signs out every phone.
- It also stops by itself after **15 minutes** without activity from a paired phone, when the launcher is restarted, and when the TV reboots. Turning it on again needs a new pairing.
- **Disconnect** on the phone signs out only that phone. **Sign out phones** on the TV signs out all of them and issues a new code.

## Security model

The full list is in [Security and privacy](../SECURITY.md#phone-companion). In short:

- It listens only on the TV's private LAN address, never on every interface, and refuses non-private client addresses.
- A phone must enter the code shown on the TV. Pairing attempts are rate limited and five wrong guesses replace the code.
- Each paired phone gets a random 256-bit token, kept only in memory on the TV and in that browser tab. Every request must carry it; tokens are compared in constant time.
- Requests whose Host or Origin is not the TV's own `IP:port` are refused. This blocks DNS-rebinding attacks from other websites the phone visits.
- Only a fixed list of actions exists. App names and setting values must match what the launcher already shows.

## Limitations

- **Plain HTTP on your LAN.** There is no TLS. Someone who can capture traffic on your Wi-Fi could read the token. Do not use it on public, guest or shared networks.
- **Opening apps from the phone while another app is on screen** may be blocked by Android 10 and later, which limits activity starts from background apps. Opening apps while TV Refresh is on screen is expected to work. This has not yet been checked on hardware.
- **Network changes.** If the TV's IP address changes, turn the companion off and on again.
- **Port.** It uses port 8765, or the next free port up to 8769. The panel always shows the one in use.
- **The launcher must be running.** If Android stops the launcher process, the companion stops with it.
- The Live TV tile uses the same vendor-specific HDMI shortcut as on the TV; adapt it as described in [Build from source](build.md).

## Troubleshooting

| Problem | Try |
| --- | --- |
| "Connect the TV to your home Wi-Fi or Ethernet first" | The TV has no private IPv4 address on Wi-Fi or Ethernet. Check Settings → Network. |
| The page does not load | Check that both devices are on the same network and you typed `http://` and the port. Some routers isolate Wi-Fi clients ("AP isolation" or a guest network); turn that off or use the main network. |
| "Open this page with the TV address…" | You used a host name or a different address. Use the exact address shown on the TV. |
| "Too many tries" | Wait one minute, then use the code currently shown on the TV. |
| The phone says it is no longer paired | The companion turned off or was restarted. Turn it on and pair again. |

## For developers

- `launcher/src/com/chand/minimalhome/companion/`: plain Java with no Android imports. HTTP parsing (`HttpRequest`), responses, JSON, pairing and tokens (`PairingManager`), rate limiting, Host/Origin checks (`RequestGuard`), routing (`CompanionRouter`) and the socket server (`CompanionServer`).
- `launcher/src/com/chand/minimalhome/CompanionHost.java`: Android glue. Finds the LAN address, serves `launcher/assets/companion.html`, and runs launcher changes on the main thread.
- `launcher/assets/companion.html`: the self-contained phone page. Keep exactly one `<script>` and one `<style>` block without attributes; the server allows them by SHA-256 hash in its Content-Security-Policy.
- Checks: `bash tests/run-companion-checks.sh` or `./tests/run-companion-checks.ps1`. They need only a JDK and also run in CI.
