# Vrijgeven

## Releasesleutel

Sinds **1.1.0** wordt de APK ondertekend met de sleutel *CN=Notulist Android, O=Notulist* (alias `notulist`).

- Certificaat SHA-256: `60bc751f8f3d2294d43724a2b204616a20357a2d9fea9a69be72c81caa0576c7`
- Bestanden (niet in git, staan in `.gitignore`): `notulist-release.jks` en `keystore.properties` in de hoofdmap van
  de repo. Deze repo is openbaar: zet ze er nooit in. Bewaar ze erbuiten (bv. in een wachtwoordkluis of op de NAS): zonder deze sleutel kan geen update
  meer uitgebracht worden die over de vorige installatie heen gaat.
- In GitHub (Settings › Secrets and variables › Actions): `ANDROID_KEYSTORE_B64` (het .jks-bestand in base64) en
  `ANDROID_KEYSTORE_PASSWORD`. Daarmee bouwt `.github/workflows/release.yml` de ondertekende APK bij elke versietag.

1.0.0 was met een andere sleutel ondertekend, die verloren ging. Wie 1.0.0 heeft, moet die eerst verwijderen voor hij
1.1.0 installeert (de vergaderingen op de telefoon gaan daarbij verloren: deel eerst wat je wilt bewaren).

## Stappen

1. `versionCode` en `versionName` verhogen in `app/build.gradle.kts`; README bijwerken.
2. `.\gradlew.bat assembleRelease testDebugUnitTest` (met `JAVA_HOME` naar een JDK 17+). Met `GEMINI_API_KEY` in de
   omgeving draait ook `GeminiLiveTest` echt.
3. Handtekening nakijken: `apksigner verify --print-certs app\build\outputs\apk\release\app-release.apk` moet de
   vingerafdruk hierboven tonen.
4. In de emulator installeren en starten (eerste start: gids, Instellingen, een korte opname).
5. Committen, taggen (`v<versie>`), pushen; `gh release create v<versie> Notulist-Android-<versie>.apk`.
   Met de secrets bouwt en oplaadt de Release-workflow de APK zelf.
6. CI en Release-workflow moeten groen zijn.
