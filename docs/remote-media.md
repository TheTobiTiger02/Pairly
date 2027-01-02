# Pairly remote media preview

Use matching Windows and Android builds. Start on home Wi-Fi and pair normally. Leave the existing app installed until you have a compatible signed update. The debug APK may use a different signing key.

## What to enable

In **Continue → Settings** on Windows, grant only the features you want for each phone. A new pairing starts with no grants.

| Goal | Windows permissions and settings | Where to start |
| --- | --- | --- |
| Hear phone audio on PC | Stream audio in either direction | Select the phone and choose **Audio only**, or use the headphone button on the mirror. Approve capture on Android. |
| Hear PC sound on phone | Stream audio in either direction | Android **Remote → PC sound on this phone** |
| Watch an open window | Control PC input, apps and media + Stream and control PC windows | Android **Remote → Windows** |
| Launch an installed app | Also allow sharing activities and opening apps | Search the launcher. If the app opens slowly or uses a separate process, select its running window. |
| See and use a whole monitor | Control PC input, apps and media + Show full desktop | Android **Remote** shows the chosen monitor as a picture every two seconds (four away from home). Tap it to open it live, or pick another monitor below it. |
| Hear a streamed app | Audio permission + **Stream window audio** | Set **Also play streamed apps on PC speakers** before opening the stream. |
| Use a compatible video library | Watch recordings and edit player highlights | Start the compatible Windows player. Its title appears in Android **Continue** when it answers. |
| Unlock the PC, also right after it started | Pairly Remote, installed on the PC (see below). No grant: the phones are listed there. | Tap **Unlock** in Android **Remote** and use your fingerprint. |
| Turn the PC on | Wake PC and use wake relays. Nothing extra for UpSnap | Tap **Turn on and connect** in Android **Remote** or on Home. |
| Restart or turn it off | Lock, sleep and shut down | Android **Remote**, below the media controls. |

**Remote control is powerful.** A single-window view limits the picture sent to the phone. PC input and app-launch rights can affect other applications. Treat the phone as trusted for the whole Windows account. The PC must be awake and running Pairly. Secure desktop prompts, protected content and applications that block capture may be unavailable.

## Sound, picture and controls

- Android playback capture requires Android 10 or later and recording consent. Some apps block capture. A fresh Android approval can be required when switching from screen to audio. The standalone service creates an audio recorder without a video display or encoder.
- Set **Play on both devices** in Android Remote before starting standalone PC audio or phone mirroring. The Windows sidebar volume adjusts incoming phone audio. Stop sharing before switching sound devices.
- In the Android viewer, **⋯ → Streaming quality** selects Auto, Quality, Performance or Data Saver. Auto steps down on dropped frames or excess queue delay. Quality fixes the highest rate. Performance caps video at 6 Mbps and Data Saver at 3 Mbps. Windows phone-screen settings also have Data Saver, targeting 720p at 30 fps with a 2 Mbps video ceiling.
- On the desktop, **Keys** sends what a phone's keyboard can't press in one go (Start menu, Alt+Tab, all open windows, show desktop, close window, Task Manager). With more than one monitor, **Screen 1** switches between them or shows **All screens** in one picture, placed as in Windows' display settings.
- **Continue here** on the desktop opens what is in front on the PC in an app of this phone: the exact page or video first, then the matching app. Pages need Pairly's browser extension. With only the app to open, it says so. The desktop view closes a minute later, and the PC locks.
- **⋯ → Customize shortcuts** saves up to 12 label and key pairs per PC and app. Use **Video preset** as a starting point. Supported keys are letters, digits, SPACE, ENTER, LEFT and RIGHT.

## When away

Use Tailscale on both devices and connect once while the PC advertises its Tailscale address. Pairly races saved addresses and checks the paired certificate. A saved Tailscale address can win even when no LAN route works. Wake-on-LAN needs firmware and NIC support. A sleeping PC cannot answer through its own VPN. Away from home, leave an authorized wake relay online at home and reachable.

The optional **Pairly.Coordination** service discovers a directly reachable IPv4 address. It does not open ports, traverse arbitrary NAT, or relay media. No shared service URL ships with this preview. For a test deployment, run the ASP.NET service with a trusted HTTPS certificate and direct client connections. Set the Windows process environment variable `PAIRLY_COORDINATOR` to that HTTPS origin, restart Pairly and opt in per phone. The coordinator sees the public IP and a pairing-specific opaque lookup key. It keeps entries in memory for two minutes and refreshes every 40 seconds. Disable the grant while connected to clear the phone setting. Do not log request headers. Direct discovery still needs reachable Pairly transport and media endpoints. Prefer Tailscale on filtered networks.

### What happens at the PC meanwhile

While a phone that is connected over Tailscale shows or controls the PC, the PC's own screens stay black and its own keyboard and mouse belong to nobody. **Continue → Settings → Black screen and lock while a phone uses this PC** changes that to **Always** or **Never**. Something you send from the PC itself does not start this while you are still at the PC: only when the phone controls it after a minute without its own keyboard and mouse, or leaves home.

- **Someone uses the PC itself:** the session ends, Windows locks, and the phone says so. They sign in as usual.
- **You close the picture or leave the app:** Windows locks after about 15 seconds. While Android **Remote** is open it stays unlocked. With the picture open in the background it locks after a minute.
- **The connection drops:** the phone shows **Reconnecting** and continues within a minute, for example after changing from Wi-Fi to mobile data. After that Windows locks. Buttons and keys that were held down are let go at once.
- **Pairly crashes or hangs:** the black goes away and Windows locks by itself after about six seconds.

Limits: Windows draws its Start menu, notifications and questions for administrator rights above every other window, so these can be seen at the PC while they are open. The mouse pointer stays visible. Anyone at the PC can still turn it off.

Microsoft's own Remote Desktop ("Windows App") is different: it takes the desktop away from the PC's screen, and after a dropped connection Windows leaves it that way until someone signs in. Pairly does not change that. Handing such a session back automatically was tried and left out, because Windows shows the desktop unlocked when it does.

### Unlocking the PC

**Pairly Remote** comes with Pairly (not with the Store version) and is off until you choose **Continue → Settings → Unlock this PC from the phone → Set up** on the PC. Windows asks for administrator rights. Enter your Windows password once, then scan the code in Android **Remote → Unlock with your fingerprint**. Repeat it after changing the Windows password or the phone's fingerprints.

What it installs, all removed again with **Remove** in the same place, through Windows' **Installed apps** or together with Pairly:

- a Windows service that answers the phone on TCP port 7820 before anyone has signed in, from private and Tailscale addresses only;
- a sign-in add-on (credential provider), which hands the password to Windows' own sign-in screen. PIN, password and Windows Hello stay as they are. The PC's own display is used, so nothing is left in a Remote Desktop session.

How the password is protected:

- The PC stores it encrypted with a random key. That key is encrypted for a key that exists only in the phone's keystore and needs a fingerprint each time. Neither device can open it alone.
- The random key is replaced with every unlock. The phone checks the PC's certificate against the one in the code it scanned.
- The normal Pairly app never sees the password. Five failed tries block an address for 15 minutes.
- Someone who controls the PC as an administrator can read the password at the moment it is used, as with any sign-in.

Unlocks and refusals are in the Windows event log under **Application → Pairly Remote**. After an unlock the desktop is visible at the PC until the phone opens it.

### Administrator rights and Ctrl+Alt+Del

Windows keeps ordinary programs, and so Pairly, away from questions for administrator rights and from programs that have them. With Pairly Remote set up, the desktop view says when that is the case and offers **Show it** or **Control it**. After a fingerprint, everything you tap and type goes straight to the service until you close the picture. It also shows the lock screen and adds **Keys → Security screen** (Ctrl+Alt+Del).

The phone never takes this way through Pairly itself: any program on the PC could then say yes to its own question. Ask yourself at every prompt whether you started it, as you would at the PC. Each start and end is in the event log. Removing the phone, or another user signing in, ends it within seconds. It works in the desktop view, not in the view of a single window.

Windows accepts Ctrl+Alt+Del from a service only with the policy "Disable or enable software Secure Attention Sequence". If it isn't set, Pairly Remote sets it for half a second and removes it again. If somebody set it against that, it stays that way and the phone says so.

### Turning the PC on and off

An [UpSnap](https://github.com/seriousm4x/UpSnap) server at home can turn the PC on from anywhere. Set it up in Android **Remote → ⋮ → Turn on with UpSnap**. Use its Tailscale address, and best an UpSnap user that may only see and power this PC. Plain `http` is accepted only for private addresses and Tailscale; anything else needs `https`. A private address such as `192.168.1.10` can belong to another device on someone else's Wi-Fi, which would then receive the login unencrypted. The Tailscale address can't. The phone finds the PC in UpSnap by its network card, so connect to the PC once first. Without UpSnap, the phone wakes the PC itself at home or asks a wake relay.

Pairly on the PC starts with Windows sign-in, and right away when the phone signed in, if Pairly may start with Windows. With Pairly Remote the phone asks for your fingerprint as soon as Windows is ready. Without it, it shows **On, waiting for sign-in** until someone signs in at the PC.

After **Turn off** the phone watches for ten minutes whether the PC comes back on by itself, and says so. It can see that through UpSnap, or when Pairly connects again.

## Documents

A PDF, Office file, text file or picture that is open on the PC can be continued on a phone or tablet, and changes come back into the same file.

- **From the PC to the phone:** Home shows the document that is in front on the PC with **Continue here**; the button of the same name in the desktop view does the same. **Documents** also lists what was opened lately on the PC. Word, Excel and PowerPoint say which file a window shows, and unsaved changes are saved first. For other programs Pairly compares the window's title with the files the program has open or opened lately. With two files of the same name, or any other doubt, it shows no document and you pick one from the list.
- **The app:** Pairly asks once per kind of file and remembers it. The menu beside a document opens it in another app.
- **Turning it on:** documents use the same connection as **Continue**, so **Share what’s open with my PC** has to be on in Pairly on the device.
- **Changes:** allow **Edit documents I send** for the device on the PC (off by default; without it the phone only gets a copy to read). An app that saves into the file sends the change back with every save. An app that works on its own copy needs **Share**, then **Pairly**, then **Update on the PC**.
- **Send back** opens the document on the PC again, **Open on …** on another paired device. Both go through the PC.
- **From the phone to the PC:** share a document to Pairly and choose **Open on the PC**. It is stored in Downloads\Pairly.

What was in the file before is kept for 30 days and can be restored on either side; several saves within ten minutes count as one. If a program on the PC has the file open, the change waits and Pairly offers to close and reopen it. If the file changed on both sides, nothing is overwritten and the phone asks which version to keep, or keeps both. While you are writing on a PDF it waits until the pen rests. Without a connection, changes wait on the phone.

Which page you were on is not carried over. Unsaved changes in programs other than Office stay there.

### Writing on a PDF

On Android 12 and newer with current system updates a PDF opens in Pairly's own page, with pen, highlighter, eraser and undo. A pen writes and a finger scrolls; on a phone, or with the switch in the menu, a finger writes too. **Open in another app** is in the same menu, and another app can be made the usual one. The notes are normal PDF annotations, so every PDF program shows them.

**Sending it from the PC** works in three ways:

- **Ctrl+Alt+Right** (when shortcuts are on) sends the document in front. Without one it continues what is playing or open, as before.
- **The button in the title bar** of a program that shows a PDF. It appears when Pairly is certain which file that is, a device is connected and the title bar has room. It is a small window of Pairly's that lies over the other one; nothing is put into that program. Its menu picks another device or hides the button there.
- **Right-click a PDF, Send to phone or tablet** (on Windows 11 under **Show more options**, or with **Shift** and a right-click where the newer menu has no such entry). Only in the version from GitHub.

With several devices a small window asks where to, with the last one chosen. The first time, it also asks whether that device may change documents. If something keeps a document from going out, a notification says what.

**Watching it on the PC:** about two seconds after the pen is lifted the change is on the PC, and a window shows it, also while Acrobat still has the old version open. It opens without taking the keyboard, stays on the same page and marks pages with changes. Closed, it stays closed for that sitting. **Done** on the device brings it to the front. **Open in …** opens the file in the usual PDF program. If that one still holds the old version, Pairly brings it forward, says on top of it which file to close, and opens the new version as soon as you have: it does not close it itself, because other files may be open in its tabs. Under **Continue**, **What each phone may do**, the window, the button and the menu entry can be turned off. Without the window, a notification tells about a change that waits.

Each change sends the whole file, so large scans take longer. Writing on a signed PDF makes its signature invalid; Pairly asks first.

## Native player

The PC owns the recordings, chat index, preview frames, bookmarks and progress. Pairly uses a same-user Windows named pipe and scoped HTTPS file tickets. It does not bundle personal recordings, chat or the Windows player. A supported player must be running. Give library access only to a phone you trust to read recordings, edit highlights, update playback and chat settings and request exports.

- Pick a recording. **Bookmark** saves up to 20 seconds from the corrected phone playback time. A retry reuses that bookmark ID while the player remains open. **Highlights** supports search, gallery, favorites, rating, category, hidden items, editing and filtered playback.
- To move a recording from Windows to the phone, enable **Share activities, open apps and links**, **Control PC input, apps and media** and **Watch recordings and edit player highlights**. Turn on handoff in Android Continue. Start the recording in a compatible player. On the phone, tap the artwork, title or **Continue here** on its PC card. Pairly buffers the video before pausing Windows and starting at the confirmed position. A playback change can invalidate the card. Tap the updated recording to try again. The cast icon still streams the window when allowed.
- Tap ±5 seconds to jump. Hold to scan at 4×. Use **Timeline** for previews, **Audio** for the recording’s correction and **Resume on PC** to transfer back.
- Use **Chat** for replay, search, users, roles, time and phrase filters, badges and emotes. Long-press a message for context or a timestamp to add a sync point. Chat imports use a Twitch VOD or Windows file picker for the recording currently open on the PC. Relocating a file also uses the PC picker. Export writes CSV and VLC playlists under the player library’s Exports folder.
- Native playback serves the original MP4 with HTTP ranges. It needs enough upload bandwidth for the source bitrate. For constrained links use the adaptive app or desktop stream. A timing correction cannot repair missing source audio.

## Build and verification

Use `dotnet build Pairly.sln -c Release` for the Windows components. The sign-in add-on in `src/windows/PairlyUnlock` is C++ and is built along with `Pairly.Remote`; that needs Visual Studio or its Build Tools with the C++ tools. Run the Android unit, lint and connected suites from `src/android` using an isolated emulator. Close a running Pairly host before running the unmodified host test harness because it owns fixed ports.

### Physical validation still required

1. Compare 20 mirror drags against a regular window on the same display. Record the worst and 95th-percentile delay. Aim for a difference within one refresh. Check mixed-DPI displays and fullscreen transitions.
2. Switch between screen and audio ten times. Verify one audio stream, no video traffic in audio-only mode, denial recovery, mute restoration and behavior during calls and disconnects.
3. Play a local recording, browser video and live app for ten minutes each on home Wi-Fi and mobile data. Measure stalls and the proportion of samples within 80 ms A/V sync. Throttle 12 → 3 → 1.5 → 12 Mbps and measure adaptation within five seconds and improvement within thirty.
4. Test separate networks, blocked routes, coordinator outage, UpSnap on a real server, wake relay, a cold start with unlocking, a changed Windows password, and a removed phone.
5. Check every player control against the Windows quick start guide. Verify a phone bookmark and timing edit in Windows after reopening, then compare the exported playlists. Full feature parity remains unverified.
