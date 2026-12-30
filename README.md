# Notulist voor Android

Beperkte Android-versie van [Notulist](https://github.com/tomvercauteren77-cmd/notulist-winui), de Windows-app.
Deze versie doet drie dingen:

1. **Opnemen** met de microfoon van de telefoon. Dat loopt door met het scherm uit; pauzeren kan.
2. **Transcriberen** met Google Gemini, met sprekernamen.
3. **Samenvatten** met Gemini. **Foto's** (bv. dia's van een PowerPoint, een whiteboard of een document) worden mee
   verwerkt: de inhoud komt bij het juiste onderwerp, met een verwijzing "(foto N)".

## Nieuw in 1.2.0: sneller klaar, Word, stopknop

- **Transcriberen tijdens de opname** (schakelaar bij de opname, standaard uit; `LiveTranscriber.kt`): elk afgewerkt stuk van
  3 minuten gaat meteen naar Gemini. De verwerking achteraf doet alleen wat nog ontbreekt en wacht een lopende aanvraag af,
  zodat niets dubbel verstuurd wordt. Zijn de deelnemers of de woordenlijst intussen gewijzigd, dan vraagt de app of alles
  opnieuw moet.
- **Delen als Word-bestand** (`Docx.kt`, zonder bibliotheek), naast delen als tekst.
- **Stoppen in de melding** van de opname.
- **Wakker blijven tijdens de verwerking**: vroeger alleen tijdens de opname.
- **Analysetekst van Gemini** ("The user wants a literal transcription…", soms met het gesprek nog eens erachter) wordt
  herkend. Dat stuk wordt één keer opnieuw gevraagd; blijft het zo, dan blijft de tekst staan met een opmerking.
- Opmerkingen per stuk (`seg_000.let`) blijven bewaard als alleen een ander stuk opnieuw gaat.

## Nieuw in 1.1.1: als Gemini weigert

- `gemini-3.8-flash` weigert soms een gewone vergadering (SAFETY of OTHER, zonder categorie), door ingebouwde controles die
  niet uit te zetten zijn. Hetzelfde stuk gaat dan vanzelf naar `gemini-3.6-flash` en zo nodig naar
  `gemini-3.5-flash-lite` (`Gemini.FALLBACK_MODELS`). Ook de samenvatting doet dat.
- Weigeren ze alle drie een stuk, dan gaat de rest gewoon door. Dat stuk staat met ⚠ in de transcriptie en wordt bij een
  volgende transcriptie opnieuw geprobeerd. Vroeger hield één geweigerd stuk alles tegen.
- De melding zegt nu dat de veiligheidsfilter weigerde, niet meer "geen verbinding met Gemini".
- De instelbare veiligheidsfilters staan uit in elke aanvraag.

## Nieuw in 1.1.0 (overgenomen uit Windows 2.10-2.16)

- **Standaardmodel `gemini-3.8-flash`** (was `gemini-2.5-pro`, dat Google sinds december 2026 weigert voor nieuwe
  projecten). Bij het opstarten kijkt de app na of de gekozen modellen nog bestaan en stelt een vervanger voor (één tik).
  **Testen** in Instellingen controleert ook de modellen en laat een kort proefzinnetje uitschrijven (`assets/proefzin.wav`).
- **Antwoorden nagekeken tegen de gemeten spraak** (`Check.kt`, zoals `Util.CheckTranscript`): een stuk zonder spraak
  wordt niet verstuurd; een leeg antwoord bij spraak is een mislukking (nog een poging, niet bewaard); veel tekst bij
  bijna geen spraak wordt als vermoedelijk verzonnen weggelaten (zichtbaar als citaat); een zin die Gemini in een lus
  herhaalt, wordt na twee keer geschrapt. Een antwoord zonder afsluitreden of met SAFETY telt niet als geslaagd.
- **Afgekapt antwoord zichtbaar**: een ⚠-regel in de transcriptie en bovenaan, en de samenvatting meldt dat de
  transcriptie onvolledig is.
- **Drukte of geen netwerk**: tot 15 minuten wachten en opnieuw proberen (HTTP 503, 429, time-out), met de reden in de
  voortgang. Duidelijke oorzaak in de foutmelding (overbelast, quotum, time-out, model bestaat niet).
- **Eén mislukt stuk houdt de andere niet tegen**: de rest wordt bewaard; opnieuw tikken probeert alleen de mislukte.
- **Microfoonwaarschuwing**: 30 s geen signaal, of Android geeft de microfoon aan een andere app (telefoongesprek):
  melding op het scherm en in de meldingsbalk.
- **Actiepunten alleen bij een concrete afspraak** (instelling, standaard uit), met dezelfde regel als Windows.
- **Gids "Eerste stappen"** (`assets/starten.md`): bij de eerste start en via Instellingen.
- Verbruik (aantal aanvragen, minuten audio) in het logboek.

Niet overgenomen, want buiten het doel van deze versie: live-tekst, assistent, vergaderreeksen, agenda,
Claude/ChatGPT, computergeluid, automatische updates (een nieuwe APK download je zelf bij de releases op GitHub).

Niet in deze versie: verslag naar sjabloon, Claude, live-tekst, computergeluid, stemvoorbeelden,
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
| Controles | `Check.kt`, `ModelCheck.kt` | Spraak meten, antwoord nakijken, modellen nakijken en vervangen, proeftranscriptie. |
| Foto's | `Photos.kt` | Verkleind tot max. 2048 px, juist gedraaid (EXIF), JPEG. |
| Gegevens | `Store.kt` | Per vergadering een map in de app-opslag: `info.json`, opname, transcriptie, samenvatting, foto's. |
| Logboek | `Log.kt` | `notulist.log` (Instellingen › Logboek tonen). |

Standaardmodel: `gemini-3.8-flash` voor transcriptie en samenvatting (te wijzigen in Instellingen; `Check.PREFERRED`).

## Bouwen

Vereist: JDK 17 en de Android SDK (platform 36). Zet `sdk.dir` in `local.properties`.

```powershell
.\gradlew.bat assembleRelease testDebugUnitTest
```

De APK staat in `app\build\outputs\apk\release\app-release.apk`.

- **Ondertekening:** `keystore.properties` (niet in git) wijst naar de eigen sleutel `notulist-release.jks` (ook niet in
  git). Bewaar beide goed: een update van de app moet met dezelfde sleutel ondertekend zijn. Zonder dat bestand wordt
  de release met de debugsleutel ondertekend. Sleutel, vingerafdruk, GitHub-secrets en de stappen: `docs/vrijgeven.md`.
  **Sinds 1.1.0 een nieuwe sleutel**: wie 1.0.0 heeft, verwijdert die eerst.
- **Tests:** `CoreTest` (WAV, opdrachten) en `PortTest` (controles, wachten bij drukte, cache, modellen) draaien altijd. `GeminiLiveTest` roept Gemini echt aan, met een verzonnen gesprek
  (twee Windows-spraakstemmen) en een nagemaakte dia (`app/src/test/resources`). Hij draait alleen als `GEMINI_API_KEY` in
  de omgeving staat. Het resultaat komt in `app/build/gemini-test/`.
- **CI:** `.github/workflows/ci.yml` bouwt en test bij elke push (zonder Gemini-test) en bewaart een debug-APK.
  `release.yml` bouwt bij een versietag de ondertekende APK met de sleutel uit de GitHub-secrets en laadt hem op.

## Installeren op de telefoon

Kopieer `app-release.apk` naar de telefoon en open het bestand. Android vraagt de eerste keer om installatie uit deze
bron toe te staan. De app vraagt bij de eerste opname toestemming voor de microfoon en voor meldingen.
