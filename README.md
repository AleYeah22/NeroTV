# NeroTV

A full-screen photo slideshow app for Android TV. You manage the photos from a phone by scanning a QR code on the TV. The app's text is in Spanish.

## Features
- **Slideshow:** each photo shows for 8 s with a 1.2 s crossfade. Photos that don't fill the screen sit on a blurred, darkened copy of themselves.
- **Corner labels:** bottom-left has a QR code ("Agrega fotos") above the NeroTV badge. Bottom-right shows when the photo was taken, read from its EXIF data.
- **Phone control:** scan the QR code with a phone on the same Wi-Fi. A web page served by the TV lets you add photos, delete them, drag to reorder (press and hold), and turn random order on or off. Nothing to install on the phone, and no cloud.
- **Explosion:** press OK for a fireball and a sound effect over everything on screen.

## Install
Download `NeroTV-*.apk` from [Releases](../../releases) and sideload it: copy it to a USB stick and open it with a file manager, or run `adb install NeroTV-*.apk`.

## Remote
| Button | Action |
|---|---|
| Right / Left | Next / previous photo |
| OK | Explosion |
| Play/Pause | Pause or resume |
| Up / Menu | Show or hide the large QR code |
| Down | Random order on or off |
| Back | Close the QR code |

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

### Build the APK
```sh
./gradlew assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`

### Built-in photos (optional)
Photos in `photos/` are built into the APK. The build converts them to JPEG with macOS `sips`, so HEIC works. On first launch they're copied into the TV's photo library, and from then on they're managed from the phone like any other photo. To use another folder, add this line to `local.properties`:
```
nerotv.photosDir=/path/to/your/photos
```
If the folder is empty, the app starts with no photos, and you add them from a phone.

## Project layout
| Path | What |
|---|---|
| `app/src/main/java/.../MainActivity.java` | Slideshow, overlays, remote keys, QR codes |
| `app/src/main/java/.../PhotoServer.java` | Local web server: upload, delete, order, shuffle, thumbnails |
| `app/src/main/java/.../ExplosionView.java` | Explosion: fireball frames, flash, shockwave, sparks, shake, sound |
| `app/src/main/res/raw/upload.html` | Phone web page |
| `app/src/main/assets/explosion/` | Fireball frames (transparent WebP, 30 fps) |
| `tools/make_explosion.py` | Generates the fireball frames (numpy and Pillow) |
| `tools/make_icons.py` | Generates the icon, banner and badge from `nero_logo_original.png` |

## License
[MIT](LICENSE)
