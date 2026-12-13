# Moving from Baton to Pairly Continue

Continue is available as a preview in Pairly 1.10.0 and later. Update both devices before setting it up. Keep Baton available for rollback while you check each workflow on your hardware. The public Android APK excludes the optional Samsung Edge panel.

## Set up one device first

1. Use matching Windows and Android builds of Pairly. Continue requires Android 10 or later. Pairly’s existing connection still works with older clients. Keep any existing Pairly pairing. If only Baton is paired, use Pairly’s normal QR setup. No Baton passwords, trust keys, browser tokens, history or app choices are imported.
2. On Windows, open **Continue → Settings** and find the phone. Start with **Share activities, open apps and links**. Enable **Share handoff history** only if you want this phone to see the shared timeline. Each phone has independent grants. Re-pairing resets them.
3. On Android, open **Continue** and enable activity sharing. Grant notification access for playback. Enable accessibility and the relevant source switch only for browser pages, Maps or WhatsApp. These sources can include a URL, visible text, places, chat identifiers and draft text. Press **Continue** to return to the dashboard. Android may ask you to tap a notification to finish an opening.
4. Send a test page and return it, then try a paused video. Choose the destination app and save that choice if desired. Set a default phone on Windows when adding a second device. The PC routes handoffs between phones.
5. Turn off the corresponding Baton features as you validate each replacement. Keep only one clipboard relay, notification relay, set of global shortcuts, wake relay and browser extension active. Two wake relays on the same Android device compete for UDP port 7840.

## Browser setup

Enable **Allow browser extension** on the PC and open the extension folder from the same page. For Chromium, use **Load unpacked** in the browser’s extensions developer mode. Reload the extension and existing tabs after updates. For Firefox or Zen, run `./scripts/Build-ZenExtension.ps1` from the repository root and load `artifacts/browser/pairly-zen.xpi` as a temporary add-on via `about:debugging`. This build is unsigned. Temporary installation ends on browser restart.

Approve the browser in Pairly only when you just requested it. Remove an approval in Continue settings to disconnect the browser. The extension has broad tab and page access to identify playback, seek, scroll and return to existing tabs.

## Optional features

| Workflow | Setup and limits |
| --- | --- |
| PC remote | Grant PC input for the touchpad, keyboard, media controls, volume and shortcuts. Power actions have a separate grant. Save work before testing sleep or shutdown. |
| PC window on Android | Grant activity sharing and window streaming. This allows input into the streamed window. Choose quality and enable window audio if wanted. Protected video and some elevated apps may block capture or input. |
| Phone screen on PC | Use Pairly’s existing screen mirror. Optional keep-ready retains an approved capture for up to four idle hours. Use Stop to end it early. |
| Sound without video | Grant audio and use the remote’s speaker or headphone controls. Android requires recording and projection approval for playback capture. Apps may prevent capture. |
| Files and local playback | Add specific folders under Continue settings and grant read access. Browse from the phone’s folder button. Downloads go to Download/Pairly. Local media handoffs can play from the PC without sharing a whole directory. |
| Wake and hotspot | Configure Wake-on-LAN on the PC. Grant wake and optionally enable a relay on an Android device that stays home. For hotspot, allow requests on both ends and use a saved Windows Wi-Fi profile. Android opens settings for you to turn it on. |
| Faster handoffs | Optional shortcuts, Quick Settings tiles, share sheet, notification actions, return suggestions and Bluetooth proximity. Three-finger gestures require Power mode and can be excluded per app. Samsung Edge requires a build with Samsung Look SDK jars in `src/android/app/libs` (slook_v1.4.0.jar and sdk-v1.0.0.jar). These jars are not distributed here. |
| Everyday sync | Keep using Pairly’s existing SMS, calls, photo, file, app, clipboard and notification controls. Continue adds notification filters and optional local verification-code copying. |

## Rollback and retirement

Disable the affected grants and Android switches, stop active streams and remove browser approvals. Restore only the equivalent Baton features. Existing Pairly pairings and downloaded files can stay in place.

Before retiring Baton, verify real browser approval and revocation, two phones and a tablet, idle reconnect and offline recovery, app choices, local media seek and return, stream quality under load, both audio directions and speaker restoration, call routing, gestures, wake, hotspot and notification deduplication. Test the ordinary build without the Samsung SDK as well as a supported Samsung device. Verify rollback and upgrades on both ends before publishing a replacement or marking Baton superseded.
