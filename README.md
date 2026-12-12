# FLUX for Android

Native Kotlin media browser for Android 8.0 and later. The app uses Android views, VideoLAN libVLC and the FLUX Teleparty protocol over Syncplay.

## Build

Use JDK 21, Android SDK Platform 35 and Android Build Tools 35.0.0. Set ANDROID_HOME or configure sdk.dir in local.properties for your machine. Run from the repository root.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
adb install -r build/outputs/apk/debug/FLUX-android-debug.apk
```

The debug APK contains the native VLC libraries for multiple CPU architectures. Use a separate signing key for distribution.

## Using FLUX

- Browse shows Continue Watching and Top Picks. Tap Search or pull down to choose Dhaka Flix, ICC FTP or Circle FTP. Provider access depends on BDIX connectivity. Settings → Media Servers includes connection tests and the optional ICC token.
- Long-press a card for bookmarks, sharing and downloads. Library supports direct HTTP or HTTPS streams, document imports, downloads and local playback. Viewing cache is off by default.
- In the player, double-tap either side to seek. Drag vertically on the left for brightness or on the right for volume. Tap CC for tracks and subtitle import. Online search uses an OpenSubtitles application API key. The playback menu includes picture-in-picture, delays, speed and equalizer presets.
- Open Teleparty to create a room or enter a five-digit code. Each participant needs access to the provider. Teleparty exchanges provider identifiers and playback events over a TLS connection to the relay. Local files and arbitrary stream URLs cannot be shared.

## Project layout

The Android Gradle source set maps directly to Sources. Browse, Catalog, Library, Player, Resources and Teleparty follow the iOS grouping. Several related Swift files share a Kotlin file. Android packaging uses AndroidManifest.xml and res. JVM tests live under src/test/java/app/flux.

## Verification and limits

The Android 15 x86_64 emulator ran the debug APK. Playback tests used a generated two-minute MP4 over a local HTTP connection and a downloaded copy. Checks covered poster rendering, bookmarks, playback resume and picture-in-picture. The JVM suite covers episode ordering, poster metadata, Teleparty media identifiers and framing, a loopback TLS handshake, chat exchange and refusal of a rejected upgrade.

Live cross-device Teleparty synchronization, BDIX provider responses, OpenSubtitles account access and physical Android hardware remain unverified. Native Android controls, typography, menus, animations and picture-in-picture differ from SwiftUI. Android DownloadManager handles transfer scheduling and retries. The iOS manual pause and resume controls are absent. Folder paths appear as grouped labels. Search recovery and artwork inheritance are simplified.
