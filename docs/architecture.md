# Architecture

Pairly retains the existing WPF, Compose and embedded-host architecture; mirroring is a raw H.264/HEVC stream decoded with Media Foundation (docs/mirror-pipeline.md). The release-readiness pass hardens boundaries and separates UI state from transport state without introducing a framework rewrite.

## Identity, trust, and pairing

The Windows host persists a stable `hostId`, certificate, and certificate fingerprint. Its trust registry uses serialized writes, monotonically increasing revisions, checksums, redundant snapshots, DPAPI-protected secrets, and revocation tombstones. A forgotten phone cannot return from an older backup.

Android stores a `TrustedHost` containing host ID, display name, pinned fingerprint, last endpoint, stable device ID, protocol version, and encrypted trust secret. New secrets require Android Keystore; legacy v1 preferences are read only for in-place migration.

Pairing uses a short-lived setup code. Normal reconnect uses `session.challenge`, an HMAC proof in `session.authenticate`, and `session.ready`; the trust secret is never transmitted. Feature synchronization begins only in Ready. When an endpoint changes, Android rediscovers the saved `hostId`, verifies the certificate pin and challenge, then updates the endpoint without pairing again.

## Transport and lifecycle

- Loopback HTTP (`127.0.0.1:7816`) serves Windows management, media, viewer and optional browser extension surfaces.
- LAN devices use pinned WSS (`7818`) on `/ws/v1/session`.
- UDP discovery (`7817`) returns `hostId`, PC name, protocol version, secure port, and certificate fingerprint.
- Every connection has a generation. Callbacks from a replaced socket cannot change the current connection state.
- Each authenticated device has a bounded outbound queue and one writer loop, isolating slow recipients.
- Heartbeats run every 20 seconds and a connection is stale after 60 seconds.
- Android reconnects with full-jitter backoff after network changes, boot, or package replacement. Windows registers login startup after the first trusted pairing.

## Clipboard

The PC host is the authoritative relay. It assigns a relay sequence while preserving the original item ID, fans out independently to every Ready phone and the PC clipboard, and records `applied`, `failed`, or `unsupported` acknowledgements per recipient.

`ClipboardRelay` owns publication and fan-out for every capture path. Retrying an immutable copy receives its original sequence and expiry without another fan-out. Bounded receipts outlive the 50-item history window. Reconnecting recipients receive new publications; clipboard history is never replayed.

`App` owns `WindowsClipboardSync`, a message-only HWND listening to `WM_CLIPBOARDUPDATE` on the STA dispatcher. Realtime clipboard events apply directly; UI refresh is independent. Android's `PairlyConnectionService` owns capture and the newest pending copy across network reconnects. Explicit disconnect, unpairing, or disabling automatic sync stops capture and clears pending content.

The Shizuku helper (`features/shizuku`, see docs/power-mode.md) is a versioned, non-daemon UserService shared by clipboard sync, mirror input and setup. For the clipboard it reads clipboard descriptions once per second off the app's main thread. It reads payloads only after a change, establishes a startup baseline, skips sensitive clips, prefers images, and opens image URIs as shell. Its narrow AIDL API exposes metadata and bounded read-only `ParcelFileDescriptor` streams. Binding generations reject late callbacks; permission loss, binder death, and bind timeout trigger actionable states and recovery. Wireless debugging turns off by default whenever the helper connects. Foreground and explicit send paths remain usable without Shizuku.

Text is limited to 1 MiB UTF-8. PNG images are limited to 8 MiB and a 4096px long edge. Images use 256 KiB chunks with SHA-256 verification, a ten-minute lifetime, and a 64 MiB aggregate transfer reservation. Remote-origin markers prevent text/image echoes. Session, relay-sequence, and local-copy guards prevent delayed preparation or delivery from overwriting newer content. Pending retries keep the original identity and deadline. Android retains the currently applied image file until the clipboard changes, including beyond transfer expiry.

## Selected-device features

Photos, notifications, messages, files, and mirroring remain scoped to the selected phone. Clipboard alone is global.

- Media pages carry snapshot IDs, stable cursors, album/bucket metadata, orientation, and date fallbacks. The host asks the phone for page after page until a snapshot is complete, and keeps the previous snapshot's items until then, so the PC lists the whole library. Thumbnails are cached on disk under `%LOCALAPPDATA%\Pairly\thumb-cache` up to 512 MB (oldest written go first); the Photos page keeps at most about 900 decoded thumbnails in memory. Originals are streamed rather than Base64-expanded into the UI. The PC app reaches the host at `127.0.0.1`, not `localhost`: Windows tries IPv6 first for `localhost` and each new connection then waits two seconds.
- Notification snapshots reconcile removals missed while offline. Payloads include group, summary, ongoing, channel, conversation, text lines, and action metadata; PC mute preferences remain local.
- WPF collections reconcile incrementally so polling or realtime events do not recreate selections, reply drafts, expansion, or scroll state.

## Mirroring

One global mirror lease is active at a time. The Windows mirror window owns fit/fullscreen, mute, navigation, retry/permission overlays, quality state, placement, and advanced diagnostics. The receiver is the Media Foundation pipeline in `Pairly.Media` (docs/mirror-pipeline.md); input goes back on its own control socket.

Mirroring sends hardware-encoded H.264 (HEVC optional) over a raw TLS stream to the PC; `mirror-pipeline.md` describes the pipeline, quality profiles and adaptation. A new MediaProjection requires Android confirmation unless Power mode is on. Phone audio is optional and its failure falls back to video only.

## User interface

**Android** (`src/android/app/src/main/java/dev/pairly/android/ui`): one activity hosts Compose. `AppViewModel` exposes connection, permission, Shizuku and discovery state as `StateFlow`; `UiPreferences` stores appearance and onboarding progress. `PairlyApp` shows `onboarding/OnboardingScreen` until setup is finished, then `navigation/MainShell` (navigation-compose with animated transitions and shared elements) with a bottom bar (a navigation rail on wide screens); `navigation/Motion` is the one sliding transition every screen change uses. `features/Feature` is the single catalog of features, their permission explanations and setup steps, used by onboarding, **Settings → Phone features** and the detail screens; `features/sync/FeatureSwitches` remembers what the user switched off in Pairly while Android still allows it. The tabs are Home, Remote (`continuity/remote/RemoteScreen`, Android 10 and newer) and Settings. `theme/Theme` holds the light and dark colors for each accent; the default accent is the wallpaper's (Android 12 and newer), and Windows follows its own accent color in `ThemeManager`. Screens take state and callbacks only; `MainActivity` implements `FeatureActions` (permission dialogs, system settings, QR scanning) for them. Strings live in `res/values` and `res/values-de`; `LocaleText` applies the in-app language, including in the connection service.

**Windows** (`src/windows/Pairly.Windows`): `MainWindow` keeps the feature pages (Messages, Photos, Files, Apps, Settings) and their logic in code-behind partials. `MainWindow.Shell.cs` adds the navigation rail, Home, Notifications and Help; `MainWindow.Search.cs` the search box in the title bar; `MainWindow.Transfers.cs` the transfer list; `MainWindow.ConnectionCheck.cs` the connection check; `MainWindow.ReceivedFiles.cs` shows files shared from the phone (saved by the host's `FileShareReceiver`). `MainWindow.Onboarding.cs` drives the setup and add-a-device dialog, `Controls/CoachMarkOverlay` the tour, and `MainWindow.Screenshots.cs` the CI rendering mode. Text comes from `Localization/Strings.resx` and `Strings.de.resx` through `{l:Loc key}` in XAML and `L.T`/`L.F` in code.

## Continue

The desktop creates one Pairly.Continuity runtime for the embedded server. ContinuityLink reuses HostIdentity, DeviceRegistry, the authenticated WebSocket session hub and the existing stream ticket issuer. Grants are keyed by a digest of the current trust key. Activity sharing also requires Android participation. The coordinator handles device selection, remembered app choices, activity recovery and history.

Android uses PairlyConnectionService, MediaSessionRelay, the notification listener, accessibility service, Power mode helper and projection service. Continue adds no pairing listener or parallel clipboard, text or call transport. See [migration and rollback](baton-migration.md).
