# Testing

## Automated verification

Run from the repository root:

```powershell
$env:DOTNET_CLI_HOME = (Get-Location).Path
dotnet build Pairly.sln --configuration Release
dotnet run --project tests/Pairly.Tests/Pairly.Tests.csproj --configuration Release

Push-Location src\android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
Pop-Location
```

The .NET harness covers protocol compatibility, pairing and trusted reconnect, checksummed concurrent trust writes, redundant backup recovery, revocation tombstones, host identity persistence, challenge authentication, socket generations, bounded send queues, clipboard fan-out/order/acknowledgements/PNG/chunk limits, media cursor snapshots, notification reconciliation, mirror leases/adaptation markup, brokers, and embedded-host lifecycle.

Android unit tests cover pinned discovery identity, endpoint formatting, v1 trust migration, challenge authentication, reconnect backoff, clipboard limits, helper generations/revocation/restart, startup baselines, sensitive capture policy, text/image ordering, retry identity/expiry, active image retention, media paging/cursors, and notification metadata. The .NET harness also exercises Windows clipboard notifications and STA application, text/image echoes, stable retries, delayed image delivery, and session replacement. These tests briefly replace and restore the Windows clipboard; run them with the tray app stopped. Physical background behavior still requires the matrix below.

## Background clipboard matrix

Use one Windows PC and two physical Android devices with Pairly backgrounded, Samsung or another normal keyboard selected, Wireless debugging off, and no mirror session. Record actual evidence and unrun cases in `docs/clipboard-validation.md`.

- Copy text and an image from each phone, and from Windows. Verify the other two native clipboards and exactly one relay publication per copy.
- Keep a received Android image on the clipboard for more than ten minutes, then paste it into another app.
- Copy several items while disconnected, reconnect, and verify only the newest unexpired unsent copy is retried with its original item ID. Received history must not replay.
- Delay image preparation/application and follow it with text or another image; verify the newer copy remains current.
- Stop/restart Shizuku, revoke/regrant permission, close/reopen the activity, recover the phone process, and reboot. Verify automatic rebind or the displayed Shizuku restart action.
- Start Windows with `--background`, close its main window to the tray, restart it, and verify clipboard sync and the existing startup registration.

Builds and simulated lifecycle tests cannot satisfy the physical background completion gate.

## Release gates

Use `docs/release-validation.md` as the evidence sheet. A private release is not complete until it records:

- reconnect after process kill, both reboots, package update, DHCP change, sleep/wake, and Wi-Fi interruption without another pairing code;
- three-phone PC → A/B/C and A → PC/B/C clipboard delivery exactly once, including slow/offline recipients and simultaneous publications;
- a 30-minute hardware-H.264 5 GHz mirror run with rotation, congestion recovery, and measured median/p95 control latency;
- Windows at 980×640 and wider, 100/150/200% scaling, light/dark/high contrast, keyboard focus, and reduced motion, plus the custom title bar (drag, double-click maximize, Snap Layouts on the maximize button) and the solid background that replaces Mica before Windows 11 22H2;
- Android API 26, 29, 33, 34, and 36 on phone/tablet widths, 200% fonts, TalkBack, permission denial, and recovery;
- Pairly Remote: install, set up a phone, unlock after a cold start and when locked, a wrong password, update over an older version, uninstall;
- Android Remote: turn on through UpSnap, restart, turn off and ten minutes of staying off, a locked PC, and a second monitor;
- successful Windows MSIX and Android APK signature verification.

Do not convert an unrun device scenario into a pass. Preserve the observed build output, device model/API, network, test time, and failure details.

## Manual feature checks

Pair at least three phones, select each phone in Windows, and verify that photos, notifications, messages, files, and mirroring never show data from another selection. Clipboard history should show global relay metadata without retaining expired content. Confirm that phone notification dismissal and local Windows clearing are visually distinct, the photo viewer (double-click or Enter; arrow keys, wheel zoom, Esc) returns to the same place in the grid, a refresh does not move the grid, mirror unload releases its lease, and an unavailable Android permission produces an actionable state rather than a raw exception.

### Using the PC from a phone that is away

Set **Black screen and lock while a phone uses this PC** to **Always**, or connect over Tailscale. Don't try this on a PC that must not lock. Open the desktop on the phone, then check: the PC is black and the phone is not; taps, drags and typing from the phone don't end the session; a key on the PC locks it within two seconds, also with an administrator's window or question in front; the connection can drop for 30 seconds and the picture continues; after closing the picture, a minute without connection, and after ending Pairly in Task Manager, the PC shows the normal lock screen.

With two monitors, **Screen 1** switches to the second one and **All screens** shows both; a tap must land where it was made on each. **Keys** opens the Start menu, switches windows and starts Task Manager. **Continue here** opens the page or app in front on the phone, and says so when nothing fits.

### Administrator rights from the phone

Needs Pairly Remote. With the desktop open on the phone, start Registry Editor: the phone says that Windows asks, a fingerprint shows the question, **Yes** works, and the program can be used. The PC stays black and doesn't lock. **Keys → Security screen** shows Ctrl+Alt+Del. A key on the PC still locks it and ends the phone's control. Close the picture: no second `PairlyRemote.exe` is left in Task Manager. Restart the PC and unlock from the phone: Pairly runs as soon as the desktop is there.

### Documents

Open a PDF on the PC, **Continue here**, write on it in each PDF app you use and save. The PC's file must change, and **Older versions** must bring the previous state back. If the app keeps its own copy, use Share, Pairly, **Update on the PC**. Repeat with the file open in Word (the change waits, **Close and reopen** brings it in), without a connection (it arrives after reconnecting) and with changes on both sides (nothing is lost). Then send it on to a second device. With **Edit documents I send** off, the app must not be able to save.

## Running both apps on one PC

1. Quit the installed Pairly (tray icon → Exit); the development build needs the same ports.
2. `dotnet build Pairly.sln` and start `src/windows/Pairly.Windows/bin/Debug/<framework>/Pairly.Windows.exe`.
3. Start an emulator, `adb install -r src/android/app/build/outputs/apk/debug/app-debug.apk`, and pair with the 6-digit code (`Add device` on the PC).
4. Problems the PC app runs into are written to `%LOCALAPPDATA%\Pairly\logs\desktop.log`.

### Restricted settings (SMS on Android 15+)

`adb install` does not count as sideloading, so Android never blocks anything. To see what a user who installed the APK sees, push the APK to the emulator's Download folder and install it from the Files app. Then **Text messages → Turn on** must show Android's "App was denied access" notice followed by Pairly's App info steps, and coming back from App info after **⋮ → Allow restricted settings** must bring up the SMS permission dialog on its own. Android 15+ does not let an app read the restricted-settings state, so Pairly goes by the denial itself.
