# Ike's Android apps

Website: https://sikeitsike.github.io

The download buttons read `version.json` in `apex-racing-updates` and `habit-league-updates`,
so they always give the newest APK listed there. Nothing here needs changing for an app update.

Light the Map is hosted here: the APK is in `apk/`, and `lightmap/version.json` names the newest one. Both the
download button and "Check for updates" in the app read that file, so change it last, after the new APK is in place.

`apex/` plays Apex Racing in the browser. It loads the game page named in `apex-racing-updates/version.json`, so it
always has the newest version and needs no change for a game update.

`roadster/`, `waymark/`, `habit/` and `bible/` are the other four apps in the browser.

- `habit/` and `bible/` open the newest page from `habit-league-updates` and `holy-bible`, so they need no change for an app
  update. `app.html` in each is a spare for when GitHub can't be reached.
- `waymark/` opens the page in `waymark/app`. `waymark/phone.js` stands in for the phone (location, voice, address lookup),
  so a new function in `Bridge` in `MainActivity.java` needs a match there.
- `roadster/` is a copy of the files inside the APK. Replace it when there is a new APK.
- `play/load.js` is the loading screen the three of them share.
