# NeroTV

A full-screen photo slideshow app for Android TV and Android tablets. You manage the photos from a phone by scanning a QR code on the screen. The app's text is in Spanish.

## Features
- **Slideshow:** each photo shows for 8 s with a 1.2 s crossfade. Photos that don't fill the screen sit on a blurred, darkened copy of themselves.
- **Corner labels:** bottom-left has a QR code ("Agrega fotos") above the NeroTV badge. Bottom-right shows when the photo was taken, read from its EXIF data.
- **Phone control:** scan the QR code with a phone on the same Wi-Fi. A web page served by the TV lets you add photos, delete them, drag to reorder (press and hold), and turn random order on or off. Nothing to install on the phone, and no cloud.
- **Explosion:** press OK for a fireball and a sound effect over everything on screen.
- **Christmas:** all of December, OK pops a present instead: the box bounces in, its lid flies off, and confetti bursts out with a jingle.
- **Updates:** the app checks this repo's [Releases](../../releases) when it starts and every 6 hours. When there's a newer version, "Actualización disponible" shows above the date. Press ▲ (swipe up on tablets): the QR panel has an update button. OK (or a tap on it) downloads the right APK and opens Android's install prompt.
- **Burn-in protection:** every 90 s the photos and labels glide a few pixels around a small circle, too slowly to notice. The photo is enlarged about 2% so its edges never show.
- **Screensaver:** the same slideshow can be the TV's screensaver (see below).

## Install
Download the APK for your device from [Releases](../../releases):

| APK | For |
|---|---|
| `NeroTV-*-tv.apk` | Android TV / Google TV: remote control |
| `NeroTV-*-tablet.apk` | Tablets: touch gestures, can be the home app |
| `NeroTV-*-tablet-offline.apk` | Tablets, plus [offline mode](#dedicated-tablet) (blocks internet, keeps the home network) |

Sideload it: copy it to a USB stick and open it with a file manager, or run `adb install -r <file>.apk`. All three share one app id and signing key, so each installs as an update over an earlier NeroTV and keeps the photos. After that, new versions install from inside the app (see Updates above).

**Upgrading from v1.2 or earlier:** v1.3 is the first release signed with the release key, so it can't install over v1.1 or v1.2. Uninstall NeroTV first (this deletes its photos), then install v1.3. This is needed only once.

**Allowing updates:** the first time, Android asks you to let NeroTV install apps. If the TV has no such setting, allow it with adb:
```sh
adb shell appops set com.nerotv.slideshow REQUEST_INSTALL_PACKAGES allow
```
The offline tablet build blocks the internet, so it can't check for updates.
On Android 10 and later, the installer leaves you on the home screen after updating: open NeroTV again. When Android asks to let NeroTV install apps, it closes NeroTV. Switch it on, go back, and open NeroTV: the update carries on by itself.

## Remote
| Button | Action |
|---|---|
| Right / Left | Next / previous photo |
| OK | Explosion (in December: a present). With the QR code open and an update available: update |
| Play/Pause | Pause or resume |
| Up / Menu | Show or hide the large QR code |
| Down | Random order on or off |
| Back | Close the QR code |

## Touch (tablet builds)
| Gesture | Action |
|---|---|
| Swipe left / right | Next / previous photo |
| Tap | Pause or resume (closes the QR code if open) |
| Double-tap | Explosion (in December: a present) where you tap |
| Swipe up | Show or hide the large QR code |
| Swipe down | Random order on or off |

Tablet builds only. Their on-screen hints describe gestures instead of remote buttons, and say "la tablet" instead of "la TV".

## Dedicated tablet
The tablet builds can be the tablet's home app, so NeroTV starts at power-on and Home returns to it. Pick NeroTV → **Siempre** when Android asks for a home app (it asks again after each update), or set it with adb:
```sh
adb shell cmd package set-home-activity com.nerotv.slideshow/.MainActivity
```

**Offline mode** (`tablet-offline` APK only) blocks all internet traffic on the tablet but keeps the home network, so phones can still add photos. It's an always-on VPN inside NeroTV that drops every packet; local addresses (192.168.x, 10.x, 172.16–31.x) stay outside it. With lockdown, Android blocks the other apps if the VPN ever stops. It's off unless you turn it on:
```sh
adb shell appops set com.nerotv.slideshow ACTIVATE_VPN allow
adb shell settings put secure always_on_vpn_app com.nerotv.slideshow
adb shell settings put secure always_on_vpn_lockdown 1
adb reboot
```
To turn it off, set `always_on_vpn_app` to `""` and `always_on_vpn_lockdown` to `0`, then reboot.

On Android 7, don't remove apps that share the system user ID (`pm uninstall --user 0`): it can make the system crash at boot. Disable them with `pm disable-user --user 0` instead.

## Screensaver
NeroTV includes a screensaver that plays the same photos, with the date and badge (no QR code, because the phone server only runs inside the app). Any button closes it.

- **Android TV:** Settings → Device Preferences → Screen saver → NeroTV.
- **Google TV** hides other apps' screensavers from the menu, so set it once with adb:
  ```sh
  adb shell settings put secure screensaver_components com.nerotv.slideshow/.SlideshowDream
  ```
  To go back to the Chromecast photos: `adb shell settings put secure screensaver_components com.google.android.backdrop/.Backdrop`
- **TCL TVs** block apps from starting in the background, which also blocks the screensaver. Allow it for NeroTV:
  ```sh
  adb shell cmd appops set com.nerotv.slideshow APP_AUTO_START allow
  ```

## How the phone connection works
- The TV runs a small web server on port 8080, only while the app is open.
- Every request must carry the key from the QR code. The key changes every 10 minutes, and the previous key stays valid until the next change, so open pages keep working. Old links stop working after that.
- Before uploading, the phone shrinks each photo to 1920 px, converts it to JPEG (HEIC included), and sends the date it was taken.
- Photos are kept in the app's private storage, along with the saved order (`order.txt`) and the random-order setting. They survive updates, but uninstalling the app deletes them.

## Build

### One-time setup (macOS)
```sh
brew install --cask android-commandlinetools
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # JDK 17+ works
SDK=/opt/homebrew/share/android-commandlinetools/cmdline-tools/latest/bin
$SDK/sdkmanager --licenses
$SDK/sdkmanager "platforms;android-36" "build-tools;36.0.0" "platform-tools"
echo "sdk.dir=/opt/homebrew/share/android-commandlinetools" > local.properties
```

### Build the APKs
```sh
./gradlew assembleDebug
```
This builds three variants (flavor dimensions `device` × `network`; TV + offline is skipped):

| Variant | Output |
|---|---|
| `tvOnline` | `app/build/outputs/apk/tvOnline/debug/app-tv-online-debug.apk` |
| `tabletOnline` | `app/build/outputs/apk/tabletOnline/debug/app-tablet-online-debug.apk` |
| `tabletOffline` | `app/build/outputs/apk/tabletOffline/debug/app-tablet-offline-debug.apk` |

Tablet-only code is gated on `BuildConfig.TABLET` (gestures, wording). `app/src/tablet/AndroidManifest.xml` adds the home-app entry, and `app/src/offline/` holds the VPN service.

### Release key (one time)
Releases are signed with a key kept outside the repo. In-app updates only install over a build signed with the same key, so **back up the keystore and its password**: without them, devices can never be updated again. Create it once and add it to `local.properties`:
```sh
keytool -genkeypair -keystore ~/.android/nerotv-release.jks -storetype PKCS12 -alias nerotv \
    -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=NeroTV"
```
```
nerotv.keystore=/Users/<you>/.android/nerotv-release.jks
nerotv.keystorePassword=<password>
nerotv.keyAlias=nerotv
nerotv.keyPassword=<password>
```

### Publish a release
1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Run `tools/release.sh`. It builds the three release APKs, names them `NeroTV-v<version>-tv.apk`, `-tablet.apk` and `-tablet-offline.apk`, and creates the GitHub release `v<version>` with `gh`. `tools/release.sh --build` only builds them, into `dist/`.

The app looks for these asset names on the latest release, and the repo must be public, so the TV can read its releases without logging in.

To try the Christmas present in another month (debug builds only): `adb shell am start -S -n com.nerotv.slideshow/.MainActivity --ez xmas true`. Use `false` to force the explosion.

### Built-in photos (optional)
Photos in `photos/` are built into the APK. The build converts them to JPEG with macOS `sips`, so HEIC works. On first launch they're copied into the TV's photo library, and from then on they're managed from the phone like any other photo. To use another folder, add this line to `local.properties`:
```
nerotv.photosDir=/path/to/your/photos
```
If the folder is empty, the app starts with no photos, and you add them from a phone.

## Project layout
| Path | What |
|---|---|
| `app/src/main/java/.../MainActivity.java` | Slideshow, overlays, remote keys, touch gestures, QR codes |
| `app/src/main/java/.../SlideshowDream.java` | Screensaver |
| `app/src/main/java/.../SlideStage.java` | Crossfading slides, date label and badge (shared by app and screensaver) |
| `app/src/main/java/.../PhotoDecoder.java` | Photo loading: scaling, EXIF rotation, blurred background, date |
| `app/src/main/java/.../PhotoServer.java` | Local web server: upload, delete, order, shuffle, thumbnails |
| `app/src/main/java/.../PixelShift.java` | Burn-in protection: slowly moves photos and labels a few pixels |
| `app/src/offline/java/.../OfflineVpnService.java` | Offline mode: VPN that blocks internet, keeps the local network |
| `app/src/main/java/.../ExplosionView.java` | Explosion: fireball frames, flash, shockwave, sparks, shake, sound |
| `app/src/main/java/.../GiftView.java` | December's present: box, lid, confetti, sound (all drawn in code) |
| `app/src/main/java/.../Updater.java` | In-app updates: checks GitHub Releases, downloads and installs the APK |
| `app/src/main/res/raw/upload.html` | Phone web page |
| `app/src/main/assets/explosion/` | Fireball frames (transparent WebP, 30 fps) |
| `tools/make_explosion.py` | Generates the fireball frames (numpy and Pillow) |
| `tools/make_gift_sound.py` | Generates the present's pop-and-jingle sound (standard library + macOS `afconvert`) |
| `tools/release.sh` | Builds the signed release APKs and publishes the GitHub release |
| `tools/make_icons.py` | Generates the icon, banner and badge from `nero_logo_original.png` |

## License
[MIT](LICENSE)
