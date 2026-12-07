# Notulist voor Android

Beperkte Android-versie van [Notulist](https://github.com/tomvercauteren77-cmd/notulist-winui), de Windows-app.
Deze versie doet drie dingen:

1. **Opnemen** met de microfoon van de telefoon. Dat loopt door met het scherm uit; pauzeren kan.
2. **Transcriberen** met Google Gemini, met sprekernamen.
3. **Samenvatten** met Gemini. **Foto's** (bv. dia's van een PowerPoint, een whiteboard of een document) worden mee
   verwerkt: de inhoud komt bij het juiste onderwerp, met een verwijzing "(foto N)".

Niet in deze versie: verslag naar sjabloon, Word-document, Claude, live-tekst, computergeluid, stemvoorbeelden,
acties en vergaderreeksen. Daarvoor dient de Windows-versie. Waarom alleen Gemini: zie
`docs/keuze-ai.md` in de Windows-repo.

## Gebruik

1. Installeer de APK (zie hieronder) en open **Instellingen** (tandwiel). Plak je Gemini API-sleutel
   (aistudio.google.com/apikey) en tik op **Opslaan en testen**. De sleutel wordt versleuteld bewaard met de Android
   Keystore.
2. Tik op **Nieuwe vergadering**. Vul eventueel de deelnemers en de woordenlijst in (namen en vaktermen, met komma's);
   die worden onthouden voor de volgende keer.
3. Tik op **Opname starten**. Foto's neem je met **Foto nemen** of kies je met **Kiezen**. Een foto die je tijdens de
   opname neemt, krijgt het tijdstip in de opname mee.
4. Tik op **Stoppen** en daarna op **Transcriberen en samenvatten**. Je mag de app verlaten; je krijgt een melding als het
   klaar is.
5. Bekijk de samenvatting en de transcriptie, kopieer of deel ze (e-mail, WhatsApp, …). Foto's achteraf toegevoegd? Kies
   **Opnieuw samenvatten**. Deelnemers of woordenlijst aangepast? Kies **Alles opnieuw**.

## Hoe het werkt

| Onderdeel | Bestand | Wat |
|---|---|---|
| Opname | `RecorderService.kt`, `Wav.kt` | Voorgronddienst (microfoon), AudioRecord 16 kHz mono, WAV-stukken van 3 minuten (`seg_000.wav`, …). Na een onderbreking wordt de WAV-kop hersteld. |
| Verwerking | `ProcessingService.kt`, `Processor.kt` | Voorgronddienst. Transcriptie per stuk, 3 tegelijk, met cache (`seg_000.txt`); daarna de samenvatting met de foto's in één opdracht. |
| Gemini | `Gemini.kt`, `Prompts.kt` | REST `generateContent`, met nieuwe pogingen bij 429/5xx en netwerkfouten. De opdrachten komen uit de Windows-versie. |
| Foto's | `Photos.kt` | Verkleind tot max. 2048 px, juist gedraaid (EXIF), JPEG. |
| Gegevens | `Store.kt` | Per vergadering een map in de app-opslag: `info.json`, opname, transcriptie, samenvatting, foto's. |
| Logboek | `Log.kt` | `notulist.log` (Instellingen › Logboek tonen). |

Standaardmodellen: `gemini-2.5-pro` voor transcriptie en samenvatting (te wijzigen in Instellingen).

## Bouwen

Vereist: JDK 17 en de Android SDK (platform 36). Zet `sdk.dir` in `local.properties`.

```powershell
.\gradlew.bat assembleRelease testDebugUnitTest
```

De APK staat in `app\build\outputs\apk\release\app-release.apk`.

- **Ondertekening:** `keystore.properties` (niet in git) wijst naar de eigen sleutel `notulist-release.jks` (ook niet in
  git). Bewaar beide goed: een update van de app moet met dezelfde sleutel ondertekend zijn. Zonder dat bestand wordt
  de release met de debugsleutel ondertekend.
- **Tests:** `CoreTest` (WAV, opdrachten) draait altijd. `GeminiLiveTest` roept Gemini echt aan, met een verzonnen gesprek
  (twee Windows-spraakstemmen) en een nagemaakte dia (`app/src/test/resources`). Hij draait alleen als `GEMINI_API_KEY` in
  de omgeving staat. Het resultaat komt in `app/build/gemini-test/`.
- **CI:** `.github/workflows/ci.yml` bouwt en test bij elke push (zonder Gemini-test) en bewaart een debug-APK.

## Installeren op de telefoon

Kopieer `app-release.apk` naar de telefoon en open het bestand. Android vraagt de eerste keer om installatie uit deze
bron toe te staan. De app vraagt bij de eerste opname toestemming voor de microfoon en voor meldingen.
