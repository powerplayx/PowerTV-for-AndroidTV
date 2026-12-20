# PowerTV-android

A small native Android shell that opens the PowerTV web player full-screen in a
WebView:

```
https://powerplayx.com/PowerTV/
```

It adds the native pieces the browser page cannot provide on its own:

- immersive fullscreen + screen-on while watching
- HTML5 fullscreen video (`WebChromeClient` custom view)
- hardware-accelerated HLS playback with autoplay
- D-pad/OK/Back remote support (Back is forwarded to the page first)
- favourite channels mirrored into Android SharedPreferences, so they survive
  cleared WebView storage
- leanback launcher entry + 320×180 TV banner
- a simple offline error page with retry

## Build

The APK is built with the Android SDK build tools directly (no Gradle/network
required):

```bash
./build-apk.sh
```

The script locates the Android SDK (`ANDROID_SDK_ROOT`, then `ANDROID_HOME`,
then the usual Linux/Windows/macOS install paths), the newest installed
platform jar (`android-36` or later) and the JDK (17+, `JAVA_HOME`, otherwise
Android Studio's bundled runtime). It is a bash script, so run it from a POSIX
shell — on Windows that means Git Bash or WSL.

Everything can still be overridden:

```bash
ANDROID_HOME=/path/to/sdk BUILD_TOOLS=/path/to/build-tools/36.0.0 ./build-apk.sh
```

Requirements:

- build-tools 36.0.0 and a platform jar (`android-36` or newer)
- JDK 17+
- a keystore (defaults to the standard Android debug keystore)

Output:

```
PowerTV-WebView-<version>.apk        # in this directory
```

The default build is signed with the Android **debug** key, which is fine for
sideloading but not for Play Store distribution. To sign with a release key:

```bash
KEYSTORE=/path/to/release.jks \
KS_PASS=... KEY_ALIAS=... KEY_PASS=... \
./build-apk.sh
```

A Gradle project is also included (`settings.gradle.kts`, `app/build.gradle.kts`)
for use in Android Studio; `rootProject.name` is `PowerTV-android`. The manual
script is the primary path here because it needs no Gradle wrapper cache.

## Publish

`update-release.py` runs at the end of a build and publishes the APK to the
PowerTV site:

- copies it to `dist/PowerTV-WebView-<version>.apk` next to `index.php`
- rewrites the version, file name, size and SHA-256 on `download.html`
- repackages `powertv-download-page.zip`

The site root is auto-detected as `../PowerTV` (or the parent directory, or this
directory). Set `POWERTV_SITE=/path/to/site` to point it elsewhere. When there is
no `download.html` at the site root, the page and zip are left untouched and
only the APK is copied.

## App identity

| | |
|---|---|
| Project | PowerTV-android |
| Package | `com.powerplayx.powertv` |
| Version | 2.0.12 (versionCode 12) |
| Min SDK | 23 (Android 6.0) |
| Target SDK | 35 |
| Compile SDK | 36 |
| Start URL | `https://powerplayx.com/PowerTV/` |

Versions are driven by `build-number.txt`: every build increments it and
derives `2.0.<n>` (see `build-apk.sh`), then writes it back into
`app/build.gradle.kts`.

Change the URL in
`app/src/main/java/com/powerplayx/powertv/MainActivity.java` (`START_URL`) and
rebuild.

## Install

Copy the APK to an Android TV / phone and open it, or:

```bash
adb install -r PowerTV-WebView-<version>.apk
```

On Android TV the app appears in the leanback launcher with its banner. On a
phone/tablet the activity follows the device rotation and the user's rotation
lock, so locking the screen orientation keeps PowerTV in that orientation.

## Google TV troubleshooting

The app uses the platform `Theme.Material.NoActionBar.Fullscreen` theme, an
orientation that follows the user's rotation lock and a native loading/retry
screen. If the screen says
**PowerTV can't start**, the TV's Android System WebView is missing, disabled or
failed to start. Update *Android System WebView* or *Chrome* from the Play Store
(on some 2026 TV firmware, uninstalling the latest WebView update also fixes a
broken component), then reopen the app.

If it still fails, the app logs under the `PowerTV` tag:

```bash
adb logcat -s PowerTV:V AndroidRuntime:E
```
