# OFFGRID

Text people near you without internet, SIM or Wi-Fi. Phones talk to each other over
Bluetooth LE and pass messages along, so a message can hop across many phones and
even travel with someone who walks past.

- **Android**, Kotlin + Jetpack Compose, minimal English UI
- **No server, no account, no phone number.** Your identity is a key pair on the phone.
- **End-to-end encrypted** (P-256 ECDH + AES-256-GCM). Relay phones carry messages but cannot read them.
- **Store-and-forward:** messages wait on phones for up to 24 h and are handed to new neighbours.
- **SOS broadcast** with location, to everyone in reach.
- **Nearby list:** see who is in Bluetooth range and message them without a QR code. The first message reaches them as a request they can accept or block.

> **Status: first version, not yet tested on real phones.**
> The core logic (packets, crypto, routing, store-and-forward) has unit tests that pass on a laptop.
> The Bluetooth layer and the UI were written carefully but have **never been run on a device**.
> Expect to debug on hardware. Start with [Phase 0](#phase-0-test-on-real-phones).

## What it can and cannot do

| | |
|---|---|
| Direct range | about 30–100 m per hop (Bluetooth LE) |
| Beyond that | messages hop through other phones that run OFFGRID, with no practical hop limit (the one-byte counter starts at 255) |
| Far away | only when phones carrying the message move between areas, or you add relay hardware |
| Phones without the app | cannot help. Every relay must have OFFGRID installed |
| Calls | not in this version. Chat and SOS only |
| iPhone | not supported yet |

The more people nearby run it, the further a message gets. A lone pair of phones only works within Bluetooth range.

## Build

**Easiest: let GitHub build it.** Push to `main` (or run the workflow manually in the *Actions* tab).
The `Build` workflow runs the unit tests and uploads `app-debug.apk` as an artifact. Download it, copy it to
two Android phones (8.0+), install and allow "install unknown apps".

**Or locally:**

1. Install Android Studio (JDK 17 included) and open this folder. Let it sync.
2. Run the `app` configuration on a phone with USB debugging, or `gradle assembleDebug`.
3. Unit tests: `gradle testDebugUnitTest`.

No Gradle wrapper is committed. Android Studio handles it, or run `gradle wrapper` once if you have Gradle installed.

## Use

1. Open the app, enter a name, allow the Bluetooth permissions.
2. Tap the **"N nearby"** label on the Chats screen, pick a person and send a message. On their phone it appears under
   **Message requests**; they tap **Accept** (or **Block**). Or use the QR code: on the **Me** tab show your code and scan it
   with **+ → Scan QR** on the other phone.
3. Open the chat and write. *Sent* becomes *Delivered* when the other phone confirms.
4. Keep the app's notification on. It is the foreground service that keeps the mesh running with the screen off.

On Xiaomi, Oppo, Vivo, Samsung and similar phones, set battery to **Unrestricted** for OFFGRID or the system will kill the relay.

## Phase 0: test on real phones

Before building more, answer these with 2–3 phones:

1. Do two phones find each other and show "1 nearby"?
2. Does a message arrive in both directions? How many seconds does it take?
3. Walk away. At what distance does it drop, indoors and outdoors?
4. Put a third phone in the middle: does A → C work through B when A and C are out of range?
5. Turn off B's screen for 10 minutes. Does it still relay?

Please keep notes. They decide what to fix first. Known risk areas are listed below.

## Project layout

```
app/src/main/java/com/offgrid/chat/
  mesh/      Packet, Router (dedupe, TTL, store-and-forward), ForwardStore, BleTransport
  crypto/    Crypto (ECDH, HKDF, AES-GCM), Identity, ContactCard
  data/      Repository (state + glue), Storage (JSON files), models
  service/   MeshService (foreground service)
  ui/        Compose screens, theme, QR drawing
app/src/test/  JVM unit tests for packets, crypto and the router
docs/PROTOCOL.md  wire format and rules
```

`Router` and `Crypto` do not depend on Android, so they run in plain JVM tests.

## Security notes

- Contact QR codes carry a public key. Adding someone is trusting that code. Meet in person to scan.
- Names in the Nearby list are chosen by each person and are not verified. Anyone can use any name. Compare the short code, or use the QR code, if it matters.
- Block is local and silent: the sender still sees their message as delivered. There is no unblock screen yet.
- The private key is stored in the app's private storage (not in the hardware keystore) and backups are disabled.
- Messages use static–static ECDH, so there is **no forward secrecy**. If a private key leaks, old captured messages can be decrypted.
- Relays can see who talks to whom (sender and recipient ids), message size and timing, not the text.
- SOS messages are public by design.
- Nothing here has had a security review. Do not rely on it for high-risk situations.

## Known limits and risks

- Android allows about 7 simultaneous BLE connections. Dense crowds will be limited to 6 outgoing links per phone.
- BLE throughput is low (a few KB/s). Fine for text, not for media.
- Some phones cannot advertise BLE or behave oddly with many links. The first thing to check on a failing phone.
- The advertisement uses manufacturer id `0xFFFF` (reserved for testing).
- Spam control is per neighbour (token buckets), not per sender.
- Clock differences between phones are ignored. Packet age is based on when a phone received it.

## Ideas for later

Voice calls over Wi-Fi Aware for nearby phones, LoRa relay boxes for long distance, offline OpenStreetMap
for SOS locations, Hindi/Punjabi UI, iPhone app, forward-secret messaging, LE Coded PHY for longer range.

## License

Not chosen yet. Add one before accepting contributions.
