# Privacy policy

Pairly connects your own Android phones to your own Windows PC over your local network. It has no accounts, no cloud service, no analytics, and no advertising.

## What the apps access

To provide the features you turn on, the apps access the following on your devices:

- **Phone:** SMS messages, notifications, contacts, call state, photos and videos, files you choose to send, clipboard contents, and the screen when you start screen mirroring.
- **PC:** clipboard contents, files you choose to send, and the pairing information for your phones.

Each feature asks for its Android permission before it is used, and you can revoke permissions at any time in Android settings.

## Where your data goes

Pairly uses certificate-pinned connections between the PC and Android devices. The PC can relay activity details between participating devices. Continue can share app names and identifiers, window titles, playback, links, media files, artwork and reading positions. Opting into accessibility sources can include visible browser text, Maps places and directions or WhatsApp chat details and drafts. The optional browser extension reads tabs and playback and connects locally to Pairly after approval.

PC grants separately control handoff, shared history, input, window streaming and control, standalone audio, power, shared folders, wake and hotspot requests. Streamed windows and audio can contain private information. Folder access includes file names and paths. Nearby suggestions use rotating Bluetooth identifiers and may use walking state. The Remote tab shows small pictures of your monitors while it is open; they are kept in memory only. Wake relays store network addresses and a signing key on authorized devices. Verification-code copying puts recognized codes on the Windows clipboard where other local apps may read them.

Data is stored only on your devices: the PC keeps pairing data protected with Windows DPAPI and short-lived caches for photos and clipboard transfers; the phone keeps the trusted PC encrypted with Android Keystore.

Documents you continue on another device are copied there, into storage only Pairly and the app you open them with can read. Windows keeps the versions they replaced for 30 days, and a protected list of which document went to which device. Unused copies on the phone are deleted after 30 days; **Forget PC** deletes them at once, except changes that never reached the PC. Apps you open a document with may keep copies of their own.

Windows keeps a protected handoff history of up to 40 entries from the last 30 days, including activity details needed to reopen them. Clear it from Continue. Browser approvals, folder choices, app choices and device preferences persist locally. Removing access prevents future requests. Copies already saved on other devices remain there.

## Network requests outside your local network

- Optional media lookup sends titles and related search terms to YouTube or Cinemeta. YouTube artwork requests can include video identifiers. Opening a link or continuing a search also sends its contents to the destination site or app.

- The Android app checks GitHub (`api.github.com`) for new releases and downloads updates from GitHub. These requests contain no personal data beyond what any web request reveals, such as your IP address. See GitHub's privacy statement.
- The Windows app is updated by the Microsoft Store.

- If you set up UpSnap, the Android app signs in to the server address you enter to turn your PC on and to see whether it is on. The login is stored encrypted on the phone and removed with **Remove** or **Forget PC**.
- If you install Pairly Remote, your PC stores your Windows password encrypted so that your phone can unlock it. What opens it is encrypted for a key that never leaves the phone and works only with your fingerprint. Android checks the fingerprint; Pairly never receives it. Removing the phone in Pairly Remote, or uninstalling it, deletes this data from the PC. After a fingerprint in the desktop view, the phone also sees Windows' lock screen and questions for administrator rights and can answer them, until you close the picture. These pictures go directly from your PC to your phone and are not stored. **Forget PC** deletes the key on the phone.

## Deleting your data

Clear history and remove browser permissions in Continue settings. Delete downloaded files separately. On the phone, **Settings → Forget PC** removes the pairing without uninstalling.

## Contact

Questions: open an issue at https://github.com/TheTobiTiger02/Pairly/issues.
