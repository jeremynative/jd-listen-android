# JD Listen for Android

The phone side of JD Listen, a personal reader that turns books into speech on your own PC. This app shows the PC's page and adds
what a browser tab cannot do: a player on the lock screen, headset and car buttons, playing on with the screen off, and
"Add to JD Listen" in the share menu. It holds no books, no audio and no addresses: you enter the address of your own PC (over
Tailscale, for example). Without a JD Listen server it does nothing.

- `build.sh` builds the APK with the Android SDK's own tools. No Gradle and no libraries.
- Every push to `main` publishes a signed APK as release `apk-N`; add this repository to Obtainium to get updates.
- The page calls `JDAndroid.state(json)`; the app calls `jdPhone(what, value)` in the page. The sound is played by `Voice.java`, so that music from other apps can go on.
- `WHATS_NEW.md`: newest entry on top, with indented `Test:` lines; it becomes the release notes.
