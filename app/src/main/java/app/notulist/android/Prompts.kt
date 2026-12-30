package app.notulist.android

/** Opdrachten voor Gemini, overgenomen uit de Windows-versie (Notulist\Core\Prompts.cs), vereenvoudigd. */
object Prompts {
    fun names(s: String): List<String> =
        s.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun vocab(participants: String, glossary: String): String {
        var s = ""
        if (names(participants).isNotEmpty()) s += "\nDeelnemers: " + names(participants).joinToString(", ") + "."
        if (names(glossary).isNotEmpty())
            s += "\nWoordenlijst: schrijf deze woorden ALTIJD precies zo (zelfde hoofdletters, geen apostrof of andere " +
                "spelling), ook als ze klinken als een gewoon woord of een andere schrijfwijze: " +
                names(glossary).joinToString(", ") + "."
        return s
    }

    fun transcribe(participants: String, glossary: String, context: String = ""): String {
        var task = "Transcribeer het fragment van een Vlaamse (Belgisch-Nederlandse) vergadering letterlijk, woord voor woord. " +
            "Zet bij elke sprekerwissel de naam van de spreker gevolgd door een dubbelpunt (\"Naam: ...\"). "
        task += if (names(participants).isNotEmpty())
            "Leid de naam af uit de context (wie wordt aangesproken, wie antwoordt, wie wat zegt te zullen doen); gebruik " +
                "alleen namen van de deelnemers. "
        else
            "De namen zijn niet gekend: noem de sprekers \"Spreker 1\", \"Spreker 2\", … en blijf consequent, tenzij een naam " +
                "duidelijk blijkt uit wat er gezegd wordt. "
        task += "Weet je niet wie spreekt, schrijf dan \"Onbekend:\". " +
            "Begin elke spreekbeurt op een nieuwe regel, in de vorm Naam: tekst. Geen vet, geen opsommingstekens, geen kopjes. " +
            "Geen tijdstempels, geen commentaar; niets toevoegen, samenvatten of verbeteren. Spreken twee mensen " +
            "tegelijk, schrijf beide uit. Bevat het fragment geen verstaanbare spraak, antwoord dan met precies: [stilte]"
        task += vocab(participants, glossary)
        if (context.isNotBlank()) task += "\n\nVoorafgaande tekst (alleen context, NIET herhalen):\n\"…$context\""
        return task
    }

    /** Extra bij de tweede poging, als het eerste antwoord uitleg of analyse van het model zelf bevatte. */
    const val ONLY_TRANSCRIPT = "Geef alleen de uiteindelijke letterlijke transcriptie, één keer. Geen analyse, uitleg, inleiding of tweede weergave."

    /** Uit de Windows-versie (Prompts.ActionRule), voor de instelling "actiepunten alleen bij een concrete afspraak". */
    const val ACTION_RULE =
        "Een actiepunt is alleen een concrete opdracht of toezegging die in de vergadering echt uitgesproken werd: iemand " +
            "neemt iets op zich of krijgt iets toegewezen (\"ik stuur het document door\", \"Jan vraagt een offerte tegen vrijdag\"). " +
            "Maak geen actiepunt van een idee, wens, vraag, algemene vaststelling, uitleg, \"we zouden eens moeten\", of van " +
            "wat in een voorgelezen tekst, presentatie of afgespeeld fragment staat. Twijfel je, dan is het geen actiepunt."

    /**
     * @param strictActions alleen concrete afspraken als actiepunt (instelling)
     * @param incomplete uitleg als delen van de transcriptie ontbreken of afgekapt zijn: komt in de samenvatting
     */
    fun summary(m: Meeting, transcript: String, photoTimes: List<Int?>, strictActions: Boolean = false, incomplete: String? = null): String {
        val actionRule = if (strictActions) "Neem alle concrete toezeggingen op, ook kleine. $ACTION_RULE" else "Neem ALLE toezeggingen op, ook kleine."
        val gap = if (incomplete == null) "" else
            "\n- De transcriptie is onvolledig ($incomplete). Begin de samenvatting met één regel \"⚠ Onvolledige transcriptie: ...\" en verzin niets over de ontbrekende delen."
        val photos = if (photoTimes.isEmpty()) "" else buildString {
            append("\n=== FOTO'S ===\n")
            append("Na deze tekst volgen ${photoTimes.size} foto('s), genomen tijdens of bij de vergadering: bijvoorbeeld dia's van een ")
            append("presentatie (PowerPoint), een whiteboard, een flipover of een document. Verwerk hun inhoud in de samenvatting, ")
            append("bij het onderwerp waar ze bij horen: neem titels, cijfers, data, bedragen en kernpunten van de dia's over, ook ")
            append("als ze in de vergadering niet hardop gezegd werden, en verwijs ernaar als \"(foto N)\". Zijn de foto's niet ")
            append("leesbaar of niet relevant, vermeld dat kort onder Open vragen. Tijdstip in de opname per foto:\n")
            photoTimes.forEachIndexed { i, t -> append("- foto ${i + 1}: ${t?.let { fmt(it) } ?: "niet tijdens de opname genomen"}\n") }
        }
        return """
Hieronder staan de transcriptie van een vergadering en de eigen notities van de gebruiker.
Schrijf een SAMENVATTING in markdown met precies deze onderdelen:

### Kernpunten
3 tot 6 bullets.
### Besproken onderwerpen
Per onderwerp een vet kopje met de feiten in bullets.
### Beslissingen
### Actiepunten
Eén regel per actiepunt: "- **Naam**: wat, tegen wanneer". $actionRule
### Open vragen
Alleen als er iets openstaat.

Regels:
- Gebruik alleen informatie uit de transcriptie, de notities en de foto's; verzin niets. Twijfel je, zet er "(?)" achter.
- Sprekerlabels in de transcriptie kunnen fout zijn. Leid af wie een taak krijgt uit wat er gezegd wordt.
- De eigen notities van de gebruiker zijn betrouwbaar: neem elk punt eruit op.
- Wees volledig in de details: getallen, bedragen, data, tijdstippen, plaatsen/zalen, inzet, voorwaarden.
- Gebruik de juiste schrijfwijze van namen en vakjargon. Schrijf in het Nederlands.$gap

Titel: ${m.title}
Datum: ${m.dateText}
Aanwezig: ${names(m.participants).joinToString(", ").ifEmpty { "(niet opgegeven)" }}
${if (names(m.glossary).isNotEmpty()) "Woordenlijst: " + names(m.glossary).joinToString(", ") + "\n" else ""}
=== EIGEN NOTITIES ===
${m.notes.trim().ifEmpty { "(geen)" }}
$photos
=== TRANSCRIPTIE ===
$transcript
""".trimStart()
    }

    fun fmt(sec: Int) = "%02d:%02d".format(sec / 60, sec % 60)
}
