package net.bruestel.ohpanel.ui

/**
 * The start screen's words in each display language (display.language), as the ESP32's boot page has them (its
 * shared/texts/texts.json: boot_starting, boot_device, boot_connected, boot_connecting, undefined) -- the
 * device's word in full where the ESP32's display had room for 8 letters only.
 */
data class BootTexts(val starting: String, val device: String, val connected: String, val connecting: String, val undefined: String,
                     /** the start's steps (the Pro's own): the network, openHAB's item states */
                     val network: String = "Network", val items: String = "Items",
                     /** the step after an install or update: OHpanel compiled fully (SelfCompile) */
                     val optimizing: String = "Optimizing",
                     /** how long it may still take ("%d" the minutes, rounded up), and past the estimate */
                     val left: String = "about %d min left", val soon: String = "almost done",
                     /** why the start waits: under the steps, where a step's trouble is said otherwise */
                     val optimizingNote: String = "Once after an update: OHpanel is compiled for this panel, so it runs faster.") {
    companion object {
        fun of(language: String): BootTexts = (ALL[language] ?: ALL.getValue("en")).let { t ->
            val stepped = STEPS[language]?.let { (n, i) -> t.copy(network = n, items = i) } ?: t
            OPTIMIZING[language]?.let { o -> stepped.copy(optimizing = o[0], left = o[1], soon = o[2], optimizingNote = o[3]) } ?: stepped
        }

        /** the step, the time left, past the estimate, the note */
        private val OPTIMIZING = mapOf(
            "de" to listOf("Optimieren", "noch ca. %d min", "gleich fertig",
                "Einmalig nach einem Update: OHpanel wird für dieses Panel optimiert, damit es schneller läuft."),
            "fr" to listOf("Optimisation", "encore env. %d min", "presque terminé",
                "Une seule fois après une mise à jour : OHpanel est compilé pour ce panneau afin d'être plus rapide."),
            "es" to listOf("Optimizando", "quedan aprox. %d min", "casi listo",
                "Solo una vez tras una actualización: OHpanel se compila para este panel y así funciona más rápido."),
            "it" to listOf("Ottimizzazione", "ancora circa %d min", "quasi finito",
                "Una sola volta dopo un aggiornamento: OHpanel viene compilato per questo pannello, così è più veloce."),
            "nl" to listOf("Optimaliseren", "nog ca. %d min", "bijna klaar",
                "Eenmalig na een update: OHpanel wordt voor dit paneel gecompileerd, zodat het sneller werkt."),
            "pt" to listOf("A otimizar", "faltam cerca de %d min", "quase pronto",
                "Só uma vez após uma atualização: o OHpanel é compilado para este painel para funcionar mais depressa."),
            "da" to listOf("Optimerer", "ca. %d min tilbage", "næsten færdig",
                "Kun én gang efter en opdatering: OHpanel kompileres til dette panel, så det kører hurtigere."),
            "sv" to listOf("Optimerar", "ca %d min kvar", "snart klart",
                "En gång efter en uppdatering: OHpanel kompileras för den här panelen så att den går snabbare."),
            "nb" to listOf("Optimaliserer", "ca. %d min igjen", "nesten ferdig",
                "Én gang etter en oppdatering: OHpanel kompileres for dette panelet, slik at det går raskere."),
            "fi" to listOf("Optimoidaan", "noin %d min jäljellä", "melkein valmis",
                "Kerran päivityksen jälkeen: OHpanel optimoidaan tälle paneelille, jotta se toimii nopeammin."),
            "bg" to listOf("Оптимизиране", "остават около %d мин", "почти готово",
                "Еднократно след обновяване: OHpanel се компилира за този панел, за да работи по-бързо."),
            "cs" to listOf("Optimalizace", "ještě asi %d min", "skoro hotovo",
                "Jednou po aktualizaci: OHpanel se optimalizuje pro tento panel, aby běžel rychleji."),
            "el" to listOf("Βελτιστοποίηση", "περίπου %d λεπτά ακόμη", "σχεδόν έτοιμο",
                "Μία φορά μετά από ενημέρωση: το OHpanel μεταγλωττίζεται για αυτό το πάνελ, ώστε να είναι ταχύτερο."),
            "et" to listOf("Optimeerimine", "veel u %d min", "peaaegu valmis",
                "Ühe korra pärast uuendust: OHpanel kompileeritakse selle paneeli jaoks, et see töötaks kiiremini."),
            "ga" to listOf("Ag barrfheabhsú", "thart ar %d nóim fágtha", "beagnach réidh",
                "Uair amháin tar éis nuashonraithe: tiomsaítear OHpanel don phainéal seo ionas go mbeidh sé níos tapúla."),
            "hr" to listOf("Optimizacija", "još oko %d min", "skoro gotovo",
                "Jednom nakon ažuriranja: OHpanel se optimizira za ovu ploču kako bi radio brže."),
            "hu" to listOf("Optimalizálás", "még kb. %d perc", "mindjárt kész",
                "Egyszer, frissítés után: az OHpanel erre a panelre optimalizálódik, hogy gyorsabban fusson."),
            "lt" to listOf("Optimizuojama", "liko apie %d min", "beveik baigta",
                "Vieną kartą po atnaujinimo: OHpanel sukompiliuojamas šiam skydeliui, kad veiktų greičiau."),
            "lv" to listOf("Optimizē", "vēl apm. %d min", "gandrīz gatavs",
                "Vienreiz pēc atjauninājuma: OHpanel tiek kompilēts šim panelim, lai tas darbotos ātrāk."),
            "mt" to listOf("Ottimizzazzjoni", "fadal madwar %d min", "kważi lest",
                "Darba waħda wara aġġornament: OHpanel jiġi kkompilat għal dan il-panel biex jaħdem aktar malajr."),
            "pl" to listOf("Optymalizacja", "jeszcze ok. %d min", "prawie gotowe",
                "Jednorazowo po aktualizacji: OHpanel jest kompilowany dla tego panelu, aby działał szybciej."),
            "ro" to listOf("Optimizare", "încă aprox. %d min", "aproape gata",
                "O singură dată după o actualizare: OHpanel este compilat pentru acest panou, ca să meargă mai repede."),
            "sk" to listOf("Optimalizácia", "ešte asi %d min", "takmer hotovo",
                "Raz po aktualizácii: OHpanel sa optimalizuje pre tento panel, aby bežal rýchlejšie."),
            "sl" to listOf("Optimizacija", "še približno %d min", "skoraj končano",
                "Enkrat po posodobitvi: OHpanel se optimizira za to ploščo, da deluje hitreje."),
            "uk" to listOf("Оптимізація", "ще прибл. %d хв", "майже готово",
                "Один раз після оновлення: OHpanel оптимізується для цієї панелі, щоб працювати швидше."),
        )

        private val STEPS = mapOf(
            "de" to ("Netzwerk" to "Items"), "fr" to ("Réseau" to "Éléments"), "es" to ("Red" to "Elementos"),
            "it" to ("Rete" to "Elementi"), "nl" to ("Netwerk" to "Items"), "pt" to ("Rede" to "Itens"),
            "da" to ("Netværk" to "Elementer"), "sv" to ("Nätverk" to "Objekt"), "nb" to ("Nettverk" to "Elementer"),
            "fi" to ("Verkko" to "Kohteet"), "bg" to ("Мрежа" to "Елементи"), "cs" to ("Síť" to "Položky"),
            "el" to ("Δίκτυο" to "Στοιχεία"), "et" to ("Võrk" to "Elemendid"), "ga" to ("Líonra" to "Míreanna"),
            "hr" to ("Mreža" to "Stavke"), "hu" to ("Hálózat" to "Elemek"), "lt" to ("Tinklas" to "Elementai"),
            "lv" to ("Tīkls" to "Vienumi"), "mt" to ("Netwerk" to "Oġġetti"), "pl" to ("Sieć" to "Elementy"),
            "ro" to ("Rețea" to "Elemente"), "sk" to ("Sieť" to "Položky"), "sl" to ("Omrežje" to "Elementi"),
            "uk" to ("Мережа" to "Елементи"),
        )

        private val ALL = mapOf(
        "en" to BootTexts("Starting", "Device", "connected", "connecting...", "–"),
        "de" to BootTexts("Startet", "Gerät", "verbunden", "verbindet ...", "–"),
        "fr" to BootTexts("Démarrage", "Appareil", "connecté", "connexion...", "–"),
        "es" to BootTexts("Iniciando", "Equipo", "conectado", "conectando...", "–"),
        "it" to BootTexts("Avvio", "Dispositivo", "connesso", "connessione...", "–"),
        "nl" to BootTexts("Opstarten", "Apparaat", "verbonden", "verbinden...", "–"),
        "pt" to BootTexts("A iniciar", "Aparelho", "ligado", "a ligar...", "–"),
        "da" to BootTexts("Starter", "Enhed", "forbundet", "forbinder...", "–"),
        "sv" to BootTexts("Startar", "Enhet", "ansluten", "ansluter...", "–"),
        "nb" to BootTexts("Starter", "Enhet", "tilkoblet", "kobler til...", "–"),
        "fi" to BootTexts("Käynnistyy", "Laite", "yhdistetty", "yhdistää...", "–"),
        "bg" to BootTexts("Стартира", "Уред", "свързан", "свързване...", "–"),
        "cs" to BootTexts("Spouští se", "Zařízení", "připojeno", "připojuje...", "–"),
        "el" to BootTexts("Εκκίνηση", "Συσκευή", "συνδεδεμένο", "σύνδεση...", "–"),
        "et" to BootTexts("Käivitub", "Seade", "ühendatud", "ühendab...", "–"),
        "ga" to BootTexts("Ag tosú", "Gléas", "ceangailte", "ag ceangal...", "–"),
        "hr" to BootTexts("Pokreće se", "Uređaj", "povezano", "povezivanje...", "–"),
        "hu" to BootTexts("Indul", "Eszköz", "csatlakozva", "csatlakozik...", "–"),
        "lt" to BootTexts("Paleidžiama", "Aparatas", "prijungta", "jungiamasi...", "–"),
        "lv" to BootTexts("Startē", "Ierīce", "savienots", "savienojas...", "–"),
        "mt" to BootTexts("Qed jibda", "Apparat", "konness", "qed jikkonnettja...", "–"),
        "pl" to BootTexts("Uruchamianie", "Urządzenie", "połączono", "łączenie...", "–"),
        "ro" to BootTexts("Pornește", "Aparat", "conectat", "se conectează...", "–"),
        "sk" to BootTexts("Spúšťa sa", "Zariadenie", "pripojené", "pripája sa...", "–"),
        "sl" to BootTexts("Zaganja se", "Naprava", "povezano", "povezovanje...", "–"),
        "uk" to BootTexts("Запуск", "Пристрій", "підключено", "підключення...", "–"),
        )
    }
}
