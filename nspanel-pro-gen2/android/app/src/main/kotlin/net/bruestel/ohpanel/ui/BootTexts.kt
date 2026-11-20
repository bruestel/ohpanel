package net.bruestel.ohpanel.ui

/**
 * The start screen's words in each display language (display.language), as the ESP32's boot page has them (its
 * components/app_display/texts.json: boot_starting, boot_device, boot_connected, boot_connecting, undefined) -- the
 * device's word in full where the ESP32's display had room for 8 letters only.
 */
data class BootTexts(val starting: String, val device: String, val connected: String, val connecting: String, val undefined: String,
                     /** the start's steps (the Pro's own): the network, openHAB's item states */
                     val network: String = "Network", val items: String = "Items") {
    companion object {
        fun of(language: String): BootTexts = (ALL[language] ?: ALL.getValue("en")).let { t ->
            STEPS[language]?.let { (n, i) -> t.copy(network = n, items = i) } ?: t
        }

        private val STEPS = mapOf(
            "de" to ("Netzwerk" to "Items"), "fr" to ("Réseau" to "Éléments"), "es" to ("Red" to "Elementos"),
            "it" to ("Rete" to "Elementi"), "nl" to ("Netwerk" to "Items"), "pt" to ("Rede" to "Itens"),
            "da" to ("Netværk" to "Elementer"), "sv" to ("Nätverk" to "Objekt"), "nb" to ("Nettverk" to "Elementer"),
            "fi" to ("Verkko" to "Kohteet"), "bg" to ("Мрежа" to "Елементи"), "cs" to ("Síť" to "Položky"),
            "el" to ("Δίκτυο" to "Στοιχεία"), "et" to ("Võrk" to "Elemendid"), "ga" to ("Líonra" to "Míreanna"),
            "hr" to ("Mreža" to "Stavke"), "hu" to ("Hálózat" to "Elemek"), "lt" to ("Tinklas" to "Elementai"),
            "lv" to ("Tīkls" to "Vienumi"), "mt" to ("Netwerk" to "Oġġetti"), "pl" to ("Sieć" to "Elementy"),
            "ro" to ("Rețea" to "Elemente"), "sk" to ("Sieť" to "Položky"), "sl" to ("Omrežje" to "Elementi"),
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
        )
    }
}
