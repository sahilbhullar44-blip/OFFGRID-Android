# OFFGRID protocol, version 1

## Identity

- Each phone has a P-256 key pair. The public key is sent as an uncompressed point (65 bytes).
- **Node id** = first 8 bytes of SHA-256(public key).
- **Contact card** (QR text): `offgrid:1:<public key, base64url>:<name, base64url>`.
- Shared key for a pair of contacts: ECDH(my private, their public) → HKDF-SHA256
  (salt `"offgrid-v1"`, info = both public keys in sorted order) → 32 bytes.

## Packet

Big endian. 34-byte header, then payload (max 400 bytes).

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | version (high nibble, = 1) and type (low nibble) |
| 1 | 1 | TTL |
| 2 | 8 | message id (random) |
| 10 | 8 | sender node id |
| 18 | 8 | recipient node id (all zero = broadcast) |
| 26 | 8 | timestamp in ms (sender clock, informational) |
| 34 | n | payload |

Types: `1` DM, `2` SOS, `3` ACK, `4` HELLO, `5` INTRO.

- **DM payload:** `nonce(12) || AES-256-GCM(ciphertext || tag(16))`. Associated data = message id ‖ sender ‖ recipient,
  so a relay cannot retarget a ciphertext. Text is limited to 160 bytes of UTF-8.
- **SOS payload:** `flags(1)`; if `flags & 1`: `latitude float32, longitude float32`; then UTF-8 text (≤ 120 bytes). Not encrypted.
- **ACK payload:** the 8-byte id of the DM being confirmed. Addressed to the original sender.
- **INTRO payload:** `public key (65 bytes) || name (UTF-8, up to 96 bytes)`. Sent to a neighbour when a link comes up and
  on every resync. Link-local: never relayed, never stored. The receiver checks that the sender id is the hash of the key.
  It feeds the Nearby list, and lets a phone read a first message from someone who is not yet a contact (a message request).
- **HELLO payload:** up to 40 message ids (8 bytes each) that the sender carries. Link-local, never relayed.

## Relay rules

1. Drop a packet whose id was already seen (cache of 4096 ids). Remember which neighbours sent it.
2. DM for me: decrypt, show, send an ACK (TTL 255). Do not relay.
3. Anything else with TTL > 1: store it, wait a random 20–150 ms, then send it with TTL − 1 to every neighbour
   that did not already send it to us.
4. SOS is also shown to the user, then relayed like the rest.
5. An ACK (for me or not) deletes the matching DM from the store.
6. Rate limit per neighbour: 40 packets burst, 30/min refill. SOS has its own bucket: 10 burst, 12/min.

## Store and forward

- Every packet this phone sends or relays is kept for 24 h (max 500).
- When a link comes up each side sends HELLO with the ids it carries. The other side sends back, at most 25 packets,
  those that are not in the list, 60 ms apart.

## Link layer (BLE)

- GATT service `0f3e9a10-5b7c-4e2d-8a61-9c1d0e6b7a01`, one characteristic `…a11…` (write without response + notify).
- Advertisement: the service UUID plus manufacturer data `0xFFFF` containing a 4-byte tag (first 4 bytes of the node id).
- Every phone advertises, scans and runs a GATT server. **The phone with the larger tag opens the connection**, so a pair
  never has two links. After connecting it requests MTU 247, discovers the service and enables notifications.
- The client writes to the characteristic, the server notifies, so one connection carries both directions.
- A frame (one packet) is cut into chunks of `mtu − 4` bytes. Each chunk starts with a flag byte: bit 0 = first chunk,
  bit 1 = last chunk. The receiver reassembles per link (max 1024 bytes).
- Up to 6 outgoing links per phone.

## Groups, backup, unread

- A group exists only on its members' phones. A group message is one normal encrypted DM per member, so relaying, store-and-forward and ACKs are unchanged. The first byte of the decrypted payload says what it is: `0x01` group text (`gid(8) | text`), `0x02` invite (`gid(8) | keys(1) | nameLen(1) | name | keys x pub(65)`), anything else is plain text. Max 6 people. An invite is only accepted from a contact; a group message is only accepted from a member.
- Admin: the creator of a group is its admin. Only the admin can add or remove people: `0x03` update (full member list, sent to members) and `0x04` removed (sent to the person taken out). Phones ignore both unless they come from the group admin.
- Leaving: a member sends `0x05` left to the admin, who updates the others. An admin who deletes the group sends `0x04` removed to every member.
- Block: a blocked phone is ignored silently; Me, the three dots, Blocked people lists them and can unblock.
- Backup: `offgrid-backup:1:` + base64url(salt16 | nonce12 | AES-256-GCM). Key = PBKDF2-HMAC-SHA256(passphrase, 150k). Holds key pair, name, contacts, groups. No chats.
- Unread: each conversation stores the time it was last open; newer incoming messages are unread.

## Message actions and seen
- Group text is now `0x01 gid(8) | mid(8) | text`; `mid` is the author's random message id, the same on every member's phone.
- A message ref is `mid` in groups and the packet id in 1:1 chats. `gid` is all zeros for 1:1.
- Control messages, all normal encrypted DMs: `0x09` edit (`gid|ref|text`), `0x0A` delete (`gid|ref`), `0x0B` react (`gid|ref|emoji`, empty removes), `0x0C` seen (`gid|count|refs x 8`, max 30).
- Only the author may edit or delete. Anyone may react. A control message for an unknown ref is retried until the 24 h store expires.
- Seen receipts are sent when the chat is opened in the foreground, only for messages younger than 24 h.
