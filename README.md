# JARVIS for Android

Voice-controlled phone assistant: say "Jarvis, call Mom, password 1 2 4 4 2 1".

## Get the APK (no Android Studio needed)
1. Create a free GitHub repository and upload the CONTENTS of this folder (including the hidden .github folder).
2. Open the Actions tab, run "Build JARVIS APK", wait ~5 minutes.
3. Download the artifact "JARVIS-debug-apk", unzip, install app-debug.apk (allow "install unknown apps").

Or: open this folder in Android Studio and choose Build > Build APK(s).

## First run
Open the app, set your passcode, add trusted emergency contacts, tap GRANT EVERYTHING and follow each screen once, then ACTIVATE JARVIS. After this it needs no touch.

## Emergency
Say "Jarvis, emergency" (or your secret phrase). It silently texts your contacts your live location, calls the first one, and updates every 3 minutes until you say "Jarvis, I'm safe" plus your passcode. Test it with one trusted contact first. It does not replace calling emergency services.

## Honest limits
- Android never allows skipping permissions; they are granted once in setup.
- With the screen locked, calls, SMS, emergency, flashlight, volume, alarms and media work. WhatsApp, tapping and opening apps need an unlocked phone (use Smart Lock).
- Android 14+ needs one notification tap to restart JARVIS after a reboot.
- A spoken passcode can be overheard, and Google speech recognition may send audio to Google unless offline mode is on.
- The code was reviewed line by line but could not be compiled in my environment. If the cloud build fails, send me the build log and I will fix it.
