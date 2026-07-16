# YouGo Radio Stanice — Android app

Ovo je **samo Android app repo**. Web stranica/Netlify se ne dira.

App otvara postojeću produkcijsku web stranicu:

`https://yougoradio.netlify.app/`

Da bi pozadinsko slušanje radilo bez izmjene web stranice, Android app u WebView injektuje mali bridge koji presretne web `<audio>` player i prebacuje stream na native Android servis.

## Šta app radi

- WebView prikazuje postojeći YouGo Radio UI
- Media3/ExoPlayer svira radio stream native
- foreground service omogućava slušanje u pozadini
- Android media notification prikazuje aktivnu stanicu
- play/pause/previous/next rade iz statusne trake i lock screena
- Bluetooth media kontrole idu preko Android MediaSession

## GitHub upload

Uploaduj sadržaj ovog foldera u novi GitHub repo. U rootu repo-a trebaš vidjeti:

```text
.github/
app/
build.gradle
gradle.properties
settings.gradle
README.md
```

## GitHub Secrets

Za release AAB/APK trebaju postojeći secrets:

- `YGR_KEYSTORE_BASE64`
- `YGR_KEYSTORE_PASSWORD`

Ako su secrets već napravljeni u starom repo-u, u novi repo ih moraš ponovo dodati ručno.

## Build preko GitHub Actions

GitHub → Actions → **YouGoRadio Android release** → Run workflow.

Na kraju preuzmi artifact:

`YouGoRadio-Google-Play-AAB`

Za Google Play upload koristi:

`YouGoRadio-release.aab`

## Lokalno

Ako imaš instaliran Gradle:

```bash
gradle assembleDebug
gradle bundleRelease
```

Privatni `.jks` ključ se ne smije commitovati u repo.
