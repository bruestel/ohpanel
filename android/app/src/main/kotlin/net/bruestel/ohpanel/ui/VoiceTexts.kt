package net.bruestel.ohpanel.ui

/**
 * The voice assistant's words on the panel, in the panel's language (display.language; the ESP32 has no voice
 * assistant, so these are the NSPanel Pro's own): listening, waiting for the answer, nothing heard, the microphone in
 * use or not ready, the voice server not reachable or failing.
 */
data class VoiceTexts(
    val listening: String,
    val thinking: String,
    val nothingHeard: String,
    val micBusy: String,
    val micFailed: String,
    val serverUnreachable: String,
    val serverFailed: String,
) {
    companion object {
        private val ALL = mapOf(
            "en" to VoiceTexts("Listening …", "One moment …", "Nothing heard", "The microphone is in use", "The microphone is not ready", "The voice server is not reachable", "The voice server failed"),
            "de" to VoiceTexts("Ich höre …", "Einen Moment …", "Nichts gehört", "Das Mikrofon ist belegt", "Das Mikrofon ist nicht bereit", "Der Sprachserver ist nicht erreichbar", "Der Sprachserver hat einen Fehler gemeldet"),
            "fr" to VoiceTexts("J'écoute …", "Un instant …", "Rien entendu", "Le micro est occupé", "Le micro n'est pas prêt", "Le serveur vocal est injoignable", "Le serveur vocal a échoué"),
            "es" to VoiceTexts("Escuchando …", "Un momento …", "No he oído nada", "El micrófono está ocupado", "El micrófono no está listo", "El servidor de voz no responde", "El servidor de voz ha fallado"),
            "it" to VoiceTexts("Ascolto …", "Un momento …", "Non ho sentito nulla", "Il microfono è occupato", "Il microfono non è pronto", "Il server vocale non è raggiungibile", "Il server vocale ha dato errore"),
            "nl" to VoiceTexts("Ik luister …", "Een moment …", "Niets gehoord", "De microfoon is bezet", "De microfoon is niet klaar", "De spraakserver is niet bereikbaar", "De spraakserver gaf een fout"),
            "pt" to VoiceTexts("A ouvir …", "Um momento …", "Não ouvi nada", "O microfone está ocupado", "O microfone não está pronto", "O servidor de voz não está acessível", "O servidor de voz falhou"),
            "da" to VoiceTexts("Jeg lytter …", "Et øjeblik …", "Intet hørt", "Mikrofonen er optaget", "Mikrofonen er ikke klar", "Taleserveren kan ikke nås", "Taleserveren fejlede"),
            "sv" to VoiceTexts("Jag lyssnar …", "Ett ögonblick …", "Hörde ingenting", "Mikrofonen är upptagen", "Mikrofonen är inte redo", "Röstservern går inte att nå", "Röstservern misslyckades"),
            "nb" to VoiceTexts("Jeg lytter …", "Et øyeblikk …", "Hørte ingenting", "Mikrofonen er opptatt", "Mikrofonen er ikke klar", "Taleserveren kan ikke nås", "Taleserveren feilet"),
            "fi" to VoiceTexts("Kuuntelen …", "Hetki …", "En kuullut mitään", "Mikrofoni on varattu", "Mikrofoni ei ole valmis", "Puhepalvelimeen ei saada yhteyttä", "Puhepalvelin epäonnistui"),
            "bg" to VoiceTexts("Слушам …", "Един момент …", "Нищо не чух", "Микрофонът е зает", "Микрофонът не е готов", "Гласовият сървър е недостъпен", "Гласовият сървър върна грешка"),
            "cs" to VoiceTexts("Poslouchám …", "Okamžik …", "Nic jsem neslyšel", "Mikrofon je obsazený", "Mikrofon není připraven", "Hlasový server není dostupný", "Hlasový server selhal"),
            "el" to VoiceTexts("Ακούω …", "Μια στιγμή …", "Δεν άκουσα τίποτα", "Το μικρόφωνο είναι κατειλημμένο", "Το μικρόφωνο δεν είναι έτοιμο", "Ο διακομιστής φωνής δεν είναι προσβάσιμος", "Ο διακομιστής φωνής απέτυχε"),
            "et" to VoiceTexts("Kuulan …", "Hetk …", "Ei kuulnud midagi", "Mikrofon on hõivatud", "Mikrofon pole valmis", "Kõneserver pole kättesaadav", "Kõneserver ebaõnnestus"),
            "ga" to VoiceTexts("Ag éisteacht …", "Nóiméad …", "Níor chuala mé faic", "Tá an micreafón in úsáid", "Níl an micreafón réidh", "Ní féidir teacht ar an bhfreastalaí gutha", "Theip ar an bhfreastalaí gutha"),
            "hr" to VoiceTexts("Slušam …", "Trenutak …", "Ništa nisam čuo", "Mikrofon je zauzet", "Mikrofon nije spreman", "Glasovni poslužitelj nije dostupan", "Glasovni poslužitelj nije uspio"),
            "hu" to VoiceTexts("Figyelek …", "Egy pillanat …", "Nem hallottam semmit", "A mikrofon foglalt", "A mikrofon nem kész", "A hangszerver nem érhető el", "A hangszerver hibát jelzett"),
            "lt" to VoiceTexts("Klausau …", "Akimirką …", "Nieko negirdėjau", "Mikrofonas užimtas", "Mikrofonas neparuoštas", "Balso serveris nepasiekiamas", "Balso serverio klaida"),
            "lv" to VoiceTexts("Klausos …", "Mirkli …", "Neko nedzirdēju", "Mikrofons ir aizņemts", "Mikrofons nav gatavs", "Balss serveris nav sasniedzams", "Balss serveris kļūdījās"),
            "mt" to VoiceTexts("Qed nisma' …", "Mument …", "Ma smajt xejn", "Il-mikrofonu okkupat", "Il-mikrofonu mhux lest", "Is-server tal-vuċi mhux jintlaħaq", "Is-server tal-vuċi falla"),
            "pl" to VoiceTexts("Słucham …", "Chwileczkę …", "Nic nie usłyszałem", "Mikrofon jest zajęty", "Mikrofon nie jest gotowy", "Serwer głosowy jest nieosiągalny", "Serwer głosowy zgłosił błąd"),
            "ro" to VoiceTexts("Ascult …", "Un moment …", "N-am auzit nimic", "Microfonul este ocupat", "Microfonul nu este pregătit", "Serverul vocal nu este accesibil", "Serverul vocal a eșuat"),
            "sk" to VoiceTexts("Počúvam …", "Okamih …", "Nič som nepočul", "Mikrofón je obsadený", "Mikrofón nie je pripravený", "Hlasový server nie je dostupný", "Hlasový server zlyhal"),
            "sl" to VoiceTexts("Poslušam …", "Trenutek …", "Nič nisem slišal", "Mikrofon je zaseden", "Mikrofon ni pripravljen", "Glasovni strežnik ni dosegljiv", "Glasovni strežnik ni uspel"),
            "uk" to VoiceTexts("Слухаю …", "Хвилинку …", "Нічого не почуто", "Мікрофон зайнятий", "Мікрофон не готовий", "Голосовий сервер недоступний", "Помилка голосового сервера"),
        )

        fun of(language: String): VoiceTexts = ALL[language] ?: ALL.getValue("en")
    }
}
