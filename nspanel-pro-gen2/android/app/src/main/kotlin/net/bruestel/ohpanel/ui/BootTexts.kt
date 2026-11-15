package net.bruestel.ohpanel.ui

/**
 * The start screen's words in each display language (display.language), as the ESP32's boot page has them (its
 * components/app_display/texts.json: boot_starting, boot_device, boot_connected, boot_connecting, undefined) -- the
 * device's word in full where the ESP32's display had room for 8 letters only.
 */
data class BootTexts(val starting: String, val device: String, val connected: String, val connecting: String, val undefined: String) {
    companion object {
        fun of(language: String): BootTexts = ALL[language] ?: ALL.getValue("en")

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
