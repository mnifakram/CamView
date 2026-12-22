# CamView TV

A lightweight IP camera viewer for Android TV (Android 8.0 and newer).
It plays RTSP streams from Reolink, Dahua, Hikvision and other cameras or NVRs in NVR-style layouts.

## Features

- Layouts: 1, 1×2, 1+2, 2+1 (two big, one small), 2×2, 1+5, 1+7, 2×4, 3×3, 2+8, 1+12 and 4×4.
- More cameras than the layout holds are split into pages.
- Camera order is saved and can be changed from the remote.
- Camera groups (for example "Warehouse" or "Outside") choose which cameras the live view shows.
- Three picture quality modes (see below).
- The camera list and all settings are saved on the TV and survive restarts.
- Passwords are encrypted with the Android Keystore and are excluded from backups.
- An optional PIN lock hides every camera until the PIN is entered with the remote.
- Streams reconnect by themselves after network drops, with a growing delay between attempts.
- A wrong password is not retried, so the camera does not lock the account.

## Picture quality

| Mode | Grid views | One camera full screen | Use it when |
| --- | --- | --- | --- |
| Fluent | Sub stream | Sub stream | The TV is slow or the network is busy. |
| Balanced (default) | Sub stream | Main stream | Everyday use. |
| Clear | Main stream | Main stream | You want full detail everywhere and the TV can decode it. |

The sub stream is the camera's low-resolution second stream.
Many grid tiles on the main stream can exceed what an Android TV box can decode, so Clear is best with layouts of four cameras or fewer.
If a main stream cannot be decoded, the tile falls back to the sub stream on its own.
The tile badge shows which stream is playing: HD (main) or SD (sub).

## Installing on the TV

1. On the TV, open Settings → Device Preferences → About and press OK on "Build" seven times to enable developer options.
2. In Settings → Device Preferences → Developer options, turn on "USB debugging" or "Network debugging" (the name depends on the TV).
3. Note the TV's IP address from Settings → Network.
4. On the computer, connect and install:

```bash
adb connect <tv-ip>:5555
```

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

The TV shows a prompt to allow debugging the first time; accept it on the TV.
Alternatively, copy the APK to a USB stick and install it with a file manager that is allowed to install unknown apps.

## Adding cameras

Open the menu (Menu key, or Back once), choose Cameras, then Add camera.

- **Reolink:** RTSP is off by default on many models.
  Turn it on first in the Reolink app or web UI, in the network or port settings (RTSP, port 554).
  The app uses `rtsp://<ip>:554/Preview_01_main` and `Preview_01_sub`.
  For a camera on a Reolink NVR, enter the NVR's address and the camera's channel number.
- **Dahua:** the app uses `rtsp://<ip>:554/cam/realmonitor?channel=1&subtype=0&unicast=true&proto=Onvif` (main) and `subtype=1` (sub).
  The `unicast=true&proto=Onvif` part selects Dahua's standard RTSP mode, which some Dahua NVRs require.
  For a camera on a Dahua NVR, enter the NVR's address and the channel number.
  Dahua locks an account after five wrong passwords, so check the password before saving.
- **Hikvision:** the app uses `/Streaming/Channels/101` (main) and `102` (sub), adjusted for the channel.
- **Custom:** type the full RTSP URL of the main stream and, if the camera has one, the sub stream.

Use "Test main" and "Test sub" to check a stream before saving.
It is safer to create a separate, view-only user on each camera or NVR for this app.

## Remote control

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

## Groups and what the live view shows

Create groups in Cameras › Groups: choose "+ New group", name it, then tick its cameras.
A camera can be in several groups.
You can also set a camera's groups from its options in the Cameras list.

In the live view, open the menu and choose View.
Tick the groups to watch and choose Show; with nothing ticked, every camera is shown.
The choice is kept after the TV is switched off.

To take a single camera off the live view, long-press OK on its tile and choose "Remove from live view".
It stays saved: bring it back with View › Hidden cameras, or with "Show in live view" in the Cameras list.

## PIN lock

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

## Starting with the TV

Turn on "Start when the TV starts" in Settings to open the live view after the TV boots.
Many TVs only sleep when switched off with the remote, so the app simply resumes where it was.
Some TV brands block apps from starting at boot; in that case open the app from the home screen.

## Building

Requirements: JDK 17 or newer and the Android SDK (platform 36).

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

A release build needs a signing key.
Create one once and keep a backup: without the same key you cannot install updates over the existing app and would lose the saved cameras.

```bash
keytool -genkeypair -v -keystore keystore/release.jks -alias camview -keyalg RSA -keysize 4096 -validity 10000
```

Then create `keystore.properties` in the project root (it is git-ignored):

```properties
storeFile=keystore/release.jks
storePassword=<store password>
keyAlias=camview
keyPassword=<key password>
```

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

## Building on GitHub

The `Build APK` workflow runs the unit tests and lint, then builds the APK, on every push to `main`, on pull requests and when started by hand from the Actions tab.
The APK is attached to the run as the `CamViewTV-apk` artifact.
Pushing a tag such as `v1.0.1` also publishes the APK as a GitHub release.

Without signing secrets the workflow builds a debug APK, signed with a key that changes on every run.
Android refuses to install it over a build from another run, so the old app must be uninstalled first, which deletes the saved cameras.
For updates that keep the cameras, add the release key from "Building" as repository secrets in Settings › Secrets and variables › Actions:

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | The keystore file encoded with `base64 -i keystore/release.jks` |
| `RELEASE_STORE_PASSWORD` | The store password |
| `RELEASE_KEY_ALIAS` | The key alias, for example `camview` |
| `RELEASE_KEY_PASSWORD` | The key password |

```bash
base64 -i keystore/release.jks | gh secret set RELEASE_KEYSTORE_BASE64
```

Android only installs an update when its `versionCode` in `app/build.gradle.kts` is equal or higher, so raise it with each release.

## Test cameras

`tools/fake-cameras/start.sh` runs fake Reolink- and Dahua-style RTSP cameras on this computer for testing without real cameras.
It needs [mediamtx](https://github.com/bluenviron/mediamtx/releases) and ffmpeg, and listens only on 127.0.0.1:8554.
From the Android emulator, use host `10.0.2.2`, port `8554`, user `admin` and the password written in `tools/fake-cameras/mediamtx.yml`.

```bash
tools/fake-cameras/start.sh /path/to/mediamtx
```
