# Protocol

All WebSocket messages use the shared JSON envelope. The envelope version `v` is 1 and both sides require an exact match. (The `protocolVersion` 2 in discovery replies and pairing tickets names the secure pairing scheme, not the envelope.)

```json
{
  "v": 1,
  "id": "uuid",
  "type": "clipboard.item",
  "deviceId": "android-device-id",
  "seq": 42,
  "timestamp": "2026-07-15T12:00:00Z",
  "payload": {}
}
```

## Discovery and session

- Discovery v2: `hostId`, `pcName`, `protocolVersion`, `wssPort`, `certificateFingerprint`; legacy `port` remains optional.
- Setup: `pair.hello`, `pair.confirm`.
- Reconnect: `session.challenge`, `session.authenticate`, `session.ready`.
- Lifecycle: `heartbeat.ping`, `heartbeat.pong`, `device.capabilities`, `device.state`, `device.sync.request`, `command.result`, `error`.

- Endpoints: `host.endpoints` (PC to phone) lists every address the PC answers on, as `{host, port, kind, preference}` with `kind` `lan` or `tailscale`. The PC sends it right after `session.ready` and again when its network addresses change. The discovery reply carries the same list as an optional `endpoints` field.

When the saved address stops answering, the phone runs UDP discovery and a staggered race (250 ms apart) across the remembered addresses at the same time. A race attempt only wins after a TLS handshake verifies the pinned certificate, so an address is only a hint where to look. The race is what finds the PC over Tailscale off the home network.

The host does not accept feature messages before authentication. A session challenge is bound to the device ID, host ID, nonce, and challenge ID.

## Feature messages

- Clipboard: `clipboard.item`, `clipboard.ack`, `content.transfer.start`, `content.transfer.chunk`, `content.transfer.complete`. Existing payloads are preserved. The source receives its accepted `clipboard.item` as publication confirmation; retries retain item/transfer IDs and expiry and confirm the original sequence without fan-out. `POST /v1/clipboard` accepts optional `itemId` and `expiresAt` for desktop retries.
- Device permission reporting may include `clipboardBackground` (`granted`, `disabled`, or `needs_user_action`); older peers can ignore this optional key.
- It may also include `calls`, `files`, `control` and `background` (`granted` or `needs_user_action`) and `powerMode` (`ready`, `notRunning`, `notAllowed`, `notInstalled`; see docs/power-mode.md). All optional; older peers ignore them.
- `session.authenticate` can be answered with error `authentication_retry` when the challenge is stale, repeated or expired: the phone reconnects and tries again. `authentication_rejected` stays reserved for a proof that does not match the pairing.
- Media: `media.index.request`, `media.index.page`, `media.content.request`, `media.content.response`.
- Notifications: `notification.snapshot.begin`, `notification.upsert`, `notification.remove`, `notification.snapshot.end`, `notification.action`.
- SMS: `sms.thread.page`, `sms.message.page`, `sms.send`. Threads carry the contact name and the unread count as the phone knows them. `sms.thread.request` (PC to phone, `threadId`) asks for the last 100 messages of one conversation; the phone answers with an `sms.message.page`.
- Mirroring: `stream.open`, `stream.ready`, `mirror.video.format`, `mirror.quality`, `mirror.state`, `mirror.input` (navigation fallback), `mirror.stop`. Video, input and audio travel on the stream port, see `mirror-pipeline.md`. The phone sends `mirror.state` (`needs_user_action`, `denied`, `failed`, `stopped`) and the host forwards it to the PC app, which shows it in the phone-screen window.
- Media sessions: `media.session.state` (phone to PC: active sessions with title, artist, position, capabilities and a small JPEG cover), `media.session.command` (PC to phone: `play`, `pause`, `toggle`, `next`, `previous`, `stop`, `seek` with `positionMs`). Needs the notification-access grant the phone already uses for notification sync.
- Phone audio while mirroring: `stream.open` carries `audioTicket` and `audioStreamId`; the phone dials stream kind 2 and sends 10 ms records of 48 kHz 16-bit stereo PCM captured from playback (Android 10+, needs the microphone permission, asked once when mirroring starts).
- File push: `file.push.start` (PC to phone) offers a file with a single-use ticket; the phone dials the stream port as kind 5 and the PC writes exactly `byteCount` raw bytes. The phone saves to Downloads/Pairly, or into `targetPath` (a folder in shared storage, used when the PC uploads into the folder its file browser has open; needs all-files access), and answers `file.push.result` (`saved`, `failed`, `rejected`).
- Apps: `apps.list.request` / `apps.list.response` (launcher apps with 64 px PNG icons), `apps.launch` / `apps.launch.result`. Android blocks background activity starts, so launching needs the accessibility service or the "Display over other apps" grant; without either the phone reports `failed` instead of pretending.
- Calls/files: `call.ringing`, `call.active`, `call.idle`, `call.action` (`answer`, `reject`, `hangup`, `silence`; see docs/calls.md), `storage.list.request`, `storage.list.response`, `storage.file.request`, `storage.file.response`, `storage.delete.request`, `storage.mkdir.request` (`path`, `name`), `storage.rename.request` (`filePath`, `newName`; the item stays in its folder). Delete, new folder and rename are answered with a command result; names with a path separator, `.` or `..` are refused.
- Call history and dialling: `call.log.request` / `call.log.response` (the newest calls with number, contact name, `incoming`/`outgoing`/`missed`, start and duration; `error` is `permission` when the phone may not read its call log), `call.dial` (`number`; the phone places the call and keeps the audio, answered with a command result).
- File pull: `file.pull.start` (PC to phone, `filePath` in shared storage plus a single-use ticket). The phone dials the stream port as kind 5, writes the length as 8 bytes (big-endian) and then the file, and keeps the connection open until the PC answers with one byte `1`. Any size; nothing but the request and one `file.pull.result` (`sent`, or `failed` with `error`) crosses the control socket. The PC uses it for downloads from the file browser and for files dragged out of its window.
- Contacts: `contacts.request` / `contacts.response` (name, number and label of every contact number; `error` is `permission` when the phone may not read contacts). The PC asks when a new message is written, to offer recipients.
- Find my phone: `device.ring` (`ring` true or false). The phone plays its alarm sound at full alarm volume until it is stopped on the phone, stopped from the PC, or 60 seconds have passed, then restores the volume.

## Local Windows API

All HTTP management and content endpoints are loopback-only. Principal routes include:

- `POST /v1/pairing-ticket`
- `GET /v1/devices` and `DELETE /v1/devices/{deviceId}`
- `GET /v1/clipboard`, `GET /v1/clipboard/deliveries`, `POST /v1/clipboard`
- `GET /v1/clipboard/{itemId}/content`, `POST /v1/clipboard/{itemId}/ack`
- `GET /v1/media/{deviceId}` and media thumbnail/content routes
- notification, SMS, call, and storage action routes scoped by device ID
- mirror prepare/start/stop/lease routes

The only LAN HTTP upgrade allowed is HTTPS `/ws/v1/session`; phones connect to it through certificate-pinned WSS.

## Pairly Remote

The optional Windows service answers on HTTPS port 7820 before anyone has signed in, to private, Tailscale and loopback addresses only. Its certificate is its own, not Pairly's. The phone gets the fingerprint from the QR code on the PC: `pairly://remote?v=1&name=&ip=&port=&fp=&code=`, with up to five comma-separated addresses in `ip`. The code works once, for five minutes, and ends after five wrong attempts.

- `POST /v1/enroll` (`secret`, `name`, `publicKey`, optional `replaces`) returns `id` and `token`. Everything else needs `Authorization: Pairly <id>:<token>`.
- `GET /v1/state` returns `state` (`signin`, `locked`, `unlocked`), `key` and `version`. `key` is encrypted for the phone's keystore key (RSA-OAEP with SHA-1) and opens the password kept on the PC. It changes after every use.
- `POST /v1/unlock` (`key`, decrypted) returns `outcome`: `done`, `already`, `password` (Windows no longer accepts it), `refused`, `no-screen`, `key` or `busy`.
- `POST /v1/power` (`action`: `off` or `restart`).
- `/v1/control` is a WebSocket. Its first message is the decrypted `key` as text, which works once; a wrong one counts as a failure and closes with 4001. The PC answers `{type:"ready"}`. From the phone come binary input messages as on the media channel, `{type:"view", screen, width, height}` (what their coordinates refer to; screen -1 is all), `{type:"keys", keys}` and `{type:"secure"}` (Ctrl+Alt+Del). From the PC come `{type:"where", where}` (`open`, `prompt`, `locked`), JPEG pictures as binary messages while it isn't `open`, `{type:"refused"}`, and `{type:"user"}` before it closes when the account the phone was set up for isn't the one signed in. One phone at a time; the newest replaces the one before.

The desktop stream's metadata says `{type:"reach", reach}` when Pairly's own input doesn't arrive: `admin`, `prompt`, `locked` or empty.

Five failures block an address for 15 minutes (429). 401 means the phone was removed on the PC.

## Documents

Both sides say that they take documents: the phone with `documents` in `device.info`, the PC with `documents` in `access` and per device in `peers`. Older versions ignore the fields and get nothing. An activity whose window shows a document has `document: {name}`; only when it is handed over (choice kind `document`) does it also carry `size`, `id`, `token` and `editable`.

`GET` and `PUT /continuity/documents/{id}` on the pinned HTTPS port take `Authorization: Bearer <token>` and `X-Pairly-Device`. The token is an HMAC over the document and the device's trust key; the connection, the handoff permission and, for `PUT`, **Edit documents I send** (8192) are checked every time. A document the device created itself stays editable by it.

- `GET`: `X-Pairly-Have` (SHA-256 of the copy there) gives 304 when nothing changed. The reply has `X-Pairly-Hash`, `X-Pairly-Editable` and `X-Pairly-Waiting`. 410: the file is gone; 503: not connected.
- `PUT`: `X-Pairly-Hash` of the content, `X-Pairly-Base` of the content it started from, and `X-Pairly-Mode` `ask`, `replace` or `copy`. The reply's `state` is `saved`, `waiting` (a program has the file open), `conflict` or `missing`; the last two change nothing.

Session messages from the phone: `document.recent` (needs remote or desktop control; answered with `document.recents`, keys valid for that device only), `document.get {key or activity id, target}`, `document.open {id, target}`, `document.create {name}` and `document.restore {id, key}` (answered with `document.ticket`), `document.versions {id}` (answered with `document.version.list`). The PC sends `document.settled {id}` when a waiting change is in the file, and `document.changed {id}` when a document has new content that this device did not send; a page that has it open fetches it.

With `documentWindow: true` in `access` the PC shows PDFs in a window while a device writes on them. The device then may send every pause in writing, and `document.show {id}` when it is done, which only brings that window to the front. To a PC without it, and for other files, it sends `document.open`, which opens the usual program.

## Optional Continue extension

A configured desktop advertises `continuityVersion = 1` in `session.ready`. Older peers can ignore it. An authenticated physical phone sends `continuity.v1` with an inner version-1 envelope containing type, sender deviceId, id, timestamp and payload. The initial hello declares handoff participation. The PC replies with access flags. Changes to participation or grants take effect during the session.

The existing SLK1 listener on 7819 accepts kind 6 on encrypted connections using a ticket for that device and generation. Header byte 1 selects video (0), audio (1), control (2), metadata (3) or keepalive (255). Existing record formats retain their default zero byte. HTTPS on 7818 serves `/continuity/files/{token}` for authorized offers. Shared-folder leases last ten minutes and local playback leases last six hours. Disconnect clears leases.

`pc.control` carries `state`, sound and media actions, `lock`, `sleep`, `shutdown` and `restart`. `pc.state` answers with the volume and, from PCs that also know `restart` and `screens`, `locked`. `pc.view` with target `screens` (`selected`, `have`) is answered by `pc.views` with `locked`, a few program names in `windows`, and `screens`: per monitor its `key`, size, picture `id` and the picture, which is left out when its id is in `have`. Keys are `desktop` for the main monitor and `desktop:1`, `desktop:2` for the others; `pc.view` with a key as target streams that monitor. `all` is true when the PC also knows the key `desktop:all`, every monitor in one picture.

A stream to a phone survives a dropped connection for 60 seconds. Once its media channel is open again the phone sends `stream.control` with action `resume` and the PC goes on with a keyframe, or answers with the `end` record when it is too late. `end` can carry `code` `local`: someone used the PC itself, which is locked now.

The browser endpoint is `ws://127.0.0.1:7816/continuity/browser`. It accepts extension origins only and requires a per-browser approval token. Optional Android wake relays use authenticated LAN requests on UDP 7840.

Access flag 4096 was the sign-in over Remote Desktop. It is no longer used and must not be given a new meaning.
