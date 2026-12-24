# CamView

IP camera viewers for Android TV (Android 8.0 and newer) and for iPhone and iPad (iOS 16 and newer).
Both apps play RTSP streams from Reolink, Dahua, Hikvision and other cameras or NVRs in NVR-style layouts.

| Folder | App |
| --- | --- |
| `android/` | CamView TV, the Android TV app (Kotlin, Media3 ExoPlayer). See [Android TV app](#android-tv-app). |
| `iphone/` | The iPhone and iPad app (Swift, SwiftUI, VLCKit). See [iPhone and iPad app](#iphone-and-ipad-app). |
| `tools/fake-cameras/` | Fake RTSP cameras for testing both apps without real cameras. |

## Android TV app

### Features

- Layouts: 1, 1×2, 1+2, 2+1 (two big, one small), 2×2, 1+5, 1+7, 2×4, 3×3, 2+8, 1+12 and 4×4.
- More cameras than the layout holds are split into pages.
- An NVR is added once, with its address, login and channel range; each channel can be switched on or off.
- Cameras are organized in groups (for example "Administration"), and new cameras are named after their group: Administration 1, Administration 2…
- A tick box on each group and each camera shows or hides it in the live view.
- Camera order is saved and can be changed from the remote.
- Three picture quality modes (see below).
- The camera list and all settings are saved on the TV and survive restarts.
- Passwords are encrypted with the Android Keystore and are excluded from backups.
- An optional PIN lock hides every camera until the PIN is entered with the remote.
- Streams reconnect by themselves after network drops, with a growing delay between attempts.
- A wrong password is not retried, so the camera does not lock the account.

### Picture quality

| Mode | Grid views | One camera full screen | Use it when |
| --- | --- | --- | --- |
| Fluent | Sub stream | Sub stream | The TV is slow or the network is busy. |
| Balanced (default) | Sub stream | Main stream | Everyday use. |
| Clear | Main stream | Main stream | You want full detail everywhere and the TV can decode it. |

The sub stream is the camera's low-resolution second stream.
Many grid tiles on the main stream can exceed what an Android TV box can decode, so Clear is best with layouts of four cameras or fewer.
If a main stream cannot be decoded, the tile falls back to the sub stream on its own.
The tile badge shows which stream is playing: HD (main) or SD (sub).

### Installing on the TV

1. On the TV, open Settings → Device Preferences → About and press OK on "Build" seven times to enable developer options.
2. In Settings → Device Preferences → Developer options, turn on "USB debugging" or "Network debugging" (the name depends on the TV).
3. Note the TV's IP address from Settings → Network.
4. On the computer, connect and install:

```bash
adb connect <tv-ip>:5555
```

```bash
adb install -r android/app/build/outputs/apk/release/app-release.apk
```

The TV shows a prompt to allow debugging the first time; accept it on the TV.
Alternatively, copy the APK to a USB stick and install it with a file manager that is allowed to install unknown apps.

### Adding cameras

Open the menu (Menu key, or Back once) and choose Cameras.
For the cameras of an NVR, choose Add NVR (see [NVRs](#nvrs)).
For single cameras, choose Add group and name the group, such as Administration; the form for its first camera opens straight away.
To add more, choose "+ Add camera to Administration" under the group.

- **Reolink:** RTSP is off by default on many models.
  Turn it on first in the Reolink app or web UI, in the network or port settings (RTSP, port 554).
  The app uses `rtsp://<ip>:554/Preview_01_main` and `Preview_01_sub`.
- **Dahua:** the app uses `rtsp://<ip>:554/cam/realmonitor?channel=1&subtype=0&unicast=true&proto=Onvif` (main) and `subtype=1` (sub).
  The `unicast=true&proto=Onvif` part selects Dahua's standard RTSP mode, which some Dahua NVRs require.
  Dahua locks an account after five wrong passwords, so check the password with a test before saving, above all on an NVR, where every channel uses it.
- **Hikvision:** the app uses `/Streaming/Channels/101` (main) and `102` (sub), adjusted for the channel.
- **Custom:** type the full RTSP URL of the main stream and, if the camera has one, the sub stream.

The address field opens the remote's number pad, for an IP address such as 192.168.1.64.
For a host name with letters, such as a DDNS address, tick "The address is a host name" under it.
Every other text field uses the same keyboard, with letters and a row of numbers.
How that keyboard looks (QWERTY or A to Z) depends on the keyboard app of the TV.

A new camera gets the next number of its group: Administration 1, Administration 2, and so on.
Type another name to replace it.

Use "Test main" and "Test sub" to check a stream before saving.
It is safer to create a separate, view-only user on each camera or NVR for this app.

### NVRs

An NVR has one address, port and login for all of its channels.
When its IP address or password changes, edit the NVR and every one of its cameras follows.

1. In Cameras, choose Add NVR and pick the brand.
2. Enter the address, the login and the first and last channel.
3. Choose Test to check the address and login, and "Next channel" to see which channels have a camera.
4. Switch off the channels you do not want, choose the group the cameras go to, and save.

Each channel that is on becomes a camera, which can be renamed, moved and grouped like any other.
Switching a channel off hides its camera from the live view, and keeps its name, group and place.
A larger channel range adds cameras; a smaller one deletes the cameras left out, after asking.
Deleting an NVR deletes its cameras.

Cameras saved by an older version are converted the first time the new version starts.
Cameras with the same brand, address, port and login become one NVR, and keep their names, groups, order and tick boxes.
If only some cameras had been changed to a new address, two NVRs can result.
Correct the address of the old one and choose Combine when the app offers it.

### Remote control

| Key | In the grid | In full screen |
| --- | --- | --- |
| Arrows | Move between cameras; at the edge, go to the next page | Left / right: previous / next camera |
| OK | Show the camera full screen | — |
| Long-press OK | Camera options: full screen, move, reconnect, edit, remove from live view | Same |
| 1–9 | Show that camera on the page full screen | — |
| Channel up / down | Previous / next page | Previous / next camera |
| Menu | Open or close the menu bar | Open or close the menu bar |
| Back | Close the menu; press again to exit | Back to the grid |

To reorder cameras, long-press OK on a tile, choose Move, use the arrows to swap it into place, then press OK.
A camera changes places only with cameras of its own group.

### Groups and what the live view shows

The Cameras list shows each group with its cameras under it, in the order of the live view.
Cameras from older versions that were in no group are listed at the end, under "Not in a group".

Choose a group to add a camera, rename it, move it up or down, or delete it.
Deleting a group keeps its cameras, under "Not in a group".
Choose a camera to edit it, move it up or down in its group, move it to another group, or delete it.

A camera keeps its automatic name for as long as you do not change it.
Such a camera is renamed with its group, and takes the next number of its new group when it is moved.
A name you typed yourself never changes.

Each group and each camera has a tick box on the right: press Right to reach it, then OK to show or hide.
A hidden group hides all its cameras, whatever their own tick box.
The live view menu's View choice changes the same group tick boxes, and View › Hidden cameras brings back cameras hidden one by one.
To take a single camera off the live view from the grid, long-press OK on its tile and choose "Remove from live view".
All of this is kept after the TV is switched off.

### PIN lock

Turn on "PIN lock" in Settings and choose a PIN of 4 to 8 digits, entered twice.
From then on the PIN is asked when the app opens and whenever it comes back from Home, another app or standby.
While it is locked, no camera is shown or connected.

Enter the PIN with the remote's number keys, or with the arrows and OK on the on-screen keypad.
Back deletes the last digit; with nothing entered, Back closes the app.
The PIN is checked as soon as its last digit is entered.

After 5 wrong tries, each further wrong try imposes a wait: 30 seconds, then 1, 2, 4, 8 and at most 15 minutes.
The wait also applies after restarting the app.

To change or turn off the PIN, choose "PIN lock" in Settings; both ask for the current PIN.
If the PIN is forgotten, clear the app's data in the TV's Settings › Apps, which also deletes the saved cameras.

Only a salted hash of the PIN is stored, in the app's private storage, which is excluded from backups.
While a PIN is set, the app's screens are marked secure: the TV's recent-apps list, screenshots and screen casting show them as black.

### Starting with the TV

Turn on "Start when the TV starts" in Settings to open the live view after the TV boots.
Many TVs only sleep when switched off with the remote, so the app simply resumes where it was.
Some TV brands block apps from starting at boot; in that case open the app from the home screen.

### Building the TV app

Requirements: JDK 17 or newer and the Android SDK (platform 36).
Run the Gradle commands from the `android` folder.

```bash
cd android
```

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

A release build needs a signing key.
Create one once and keep a backup: without the same key you cannot install updates over the existing app and would lose the saved cameras.

```bash
keytool -genkeypair -v -keystore keystore/release.jks -alias camview -keyalg RSA -keysize 4096 -validity 10000
```

Then create `keystore.properties` in the `android` folder (it is git-ignored):

```properties
storeFile=keystore/release.jks
storePassword=<store password>
keyAlias=camview
keyPassword=<key password>
```

```bash
./gradlew assembleRelease
```

The APK is written to `android/app/build/outputs/apk/release/app-release.apk`.

### Building the TV app on GitHub

The `Build Android APK` workflow runs the unit tests and lint, then builds the APK, on every push to `main`, on pull requests and when started by hand from the Actions tab.
Changes limited to the `iphone` folder do not start it.
The APK is attached to the run as the `CamViewTV-apk` artifact.
Pushing a tag such as `v1.0.1` also publishes the APK as a GitHub release.

Without signing secrets the workflow builds a debug APK, signed with a key that changes on every run.
Android refuses to install it over a build from another run, so the old app must be uninstalled first, which deletes the saved cameras.
For updates that keep the cameras, add the release key from "Building the TV app" as repository secrets in Settings › Secrets and variables › Actions:

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | The keystore file encoded with `base64 -i keystore/release.jks` |
| `RELEASE_STORE_PASSWORD` | The store password |
| `RELEASE_KEY_ALIAS` | The key alias, for example `camview` |
| `RELEASE_KEY_PASSWORD` | The key password |

```bash
base64 -i android/keystore/release.jks | gh secret set RELEASE_KEYSTORE_BASE64
```

Android only installs an update when its `versionCode` in `android/app/build.gradle.kts` is equal or higher, so raise it with each release.

## iPhone and iPad app

The `iphone` folder holds the same viewer for iPhone and iPad (iOS 16 and newer).
It has the same layouts, NVRs, groups, show and hide switches, quality modes, PIN lock, automatic camera names and reconnection rules as the TV app.

Differences from the TV app:

- Touch instead of the remote: double-tap a tile for full screen and back, swipe left or right to change page (or camera, in full screen), and touch and hold a tile for its options.
- To move a camera, touch and hold its tile, choose "Move to another position", then tap the tile it should swap with.
- In landscape on a phone the video fills the screen and the controls hide after a few seconds; tap to show them.
- A main stream that the phone cannot decode is not switched to the sub stream automatically; choose Fluent or Balanced quality instead.
- "Keep the screen on" replaces "Start when the TV starts", for a phone or iPad used as a monitor.
- Passwords are encrypted with a key kept in the iOS Keychain on this device only, so they are not readable from backups.
- The PIN's salted hash and the wrong-try count are kept in the Keychain too; the app switcher shows a cover instead of the cameras.
- If the PIN is forgotten, delete the app and install it again: the first start after installing clears what the app left in the Keychain, along with the saved cameras.
- The phone asks once for permission to reach devices on the local network; the app needs it to reach the cameras.

Video is played by [VLCKit](https://code.videolan.org/videolan/VLCKit) 3.7.5 from VideoLAN, because iOS cannot play RTSP by itself.
VLCKit is licensed under the LGPL 2.1; its licence text is saved as `iphone/Vendor/MobileVLCKit-COPYING.txt` when it is downloaded.
VLC only reports that a stream failed, so when one does the app asks the camera directly (one RTSP request) whether the password is wrong, the channel does not exist or the camera cannot be reached.

### Building the iPhone app

Requirements: a Mac with Xcode 16.4 or newer.
VLCKit (about 230 MB) is not stored in the repository; download it once:

```bash
iphone/scripts/fetch-vlckit.sh
```

The script checks the download against a fixed SHA-256 checksum before using it.
Then open `iphone/CamView.xcodeproj` in Xcode.

To run the unit tests from the command line:

```bash
cd iphone && xcodebuild test -project CamView.xcodeproj -scheme CamView -destination 'platform=iOS Simulator,name=iPhone 16 Pro'
```

The player tests that play real streams run only when a test camera is given, for example a fake camera from `tools/fake-cameras`:

```bash
cd iphone && TEST_RUNNER_CAMVIEW_TEST_RTSP='rtsp://admin:PASSWORD@127.0.0.1:8554/Preview_01_sub' xcodebuild test -project CamView.xcodeproj -scheme CamView -destination 'platform=iOS Simulator,name=iPhone 16 Pro'
```

### Installing on an iPhone

Apple only lets apps signed with an Apple account run on an iPhone, so the app is installed from Xcode:

1. Connect the iPhone with a cable, and turn on Developer Mode on it (Settings › Privacy & Security › Developer Mode).
2. In Xcode, open the CamView target's Signing & Capabilities tab, choose your team (sign in with your Apple ID in Xcode's settings if none is listed), and change the bundle identifier if Xcode reports it is taken.
3. Choose the iPhone as the run destination and press Run.

With a free Apple ID the app stops opening after 7 days and has to be installed again from Xcode.
A paid Apple Developer account removes that limit and allows TestFlight.

### Building the iPhone app on GitHub

The `Build iPhone app` workflow runs the unit tests in the Simulator and checks that the app builds for iPhones, on every push to `main` that changes the `iphone` folder, on such pull requests and when started by hand.
It does not produce an installable app, which would need your Apple signing certificate.

## Test cameras

`tools/fake-cameras/start.sh` runs fake Reolink- and Dahua-style RTSP cameras on this computer for testing without real cameras.
It needs [mediamtx](https://github.com/bluenviron/mediamtx/releases) and ffmpeg, and listens only on 127.0.0.1:8554.
From the Android emulator, use host `10.0.2.2`, port `8554`, user `admin` and the password written in `tools/fake-cameras/mediamtx.yml`.
From the iPhone Simulator, use host `127.0.0.1` instead.

```bash
tools/fake-cameras/start.sh /path/to/mediamtx
```
