# Ike's Android apps

Website: https://sikeitsike.github.io

The download buttons read `version.json` in `apex-racing-updates` and `habit-league-updates`,
so they always give the newest APK listed there. Nothing here needs changing for an app update.

Light the Map is hosted here: the APK is in `apk/`, and `lightmap/version.json` names the newest one. Both the
download button and "Check for updates" in the app read that file, so change it last, after the new APK is in place.

`apex/` plays Apex Racing in the browser. It loads the game page named in `apex-racing-updates/version.json`, so it
always has the newest version and needs no change for a game update.

`roadster/`, `bible/` and `dayprogress/` also open in the browser.

- `bible/` opens the newest page from `holy-bible`, so it needs no change for an app update. `app.html` is a spare for when
  GitHub can't be reached, and `play/load.js` is its loading screen.
- `roadster/` is a copy of the files inside the APK. Replace it when there is a new APK.
- `dayprogress/` is a copy of the page in the `day-progress-` repo. It has no alarms. The APK (1.0) is in `apk/`; it does not
  save deadlines or ring alarms yet, so update the note in `index.html` when a fixed one replaces it.

Habit League and Waymark run only in their Android apps. `habit/` stays as a small page because the app's invite links point
to it: it shows the invite code. `waymark/app` is the source of the Android app.
