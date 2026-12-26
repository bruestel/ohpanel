package net.bruestel.ohpanel.voice.wake

import net.bruestel.ohpanel.panel.PanelConfig

/** What the panel's screen says while a wake word's training is recorded, in the panel's language; English where there is none here. */
class TrainingTexts private constructor(
    /** {p}: the person, {w}: the word or phrase */
    val hello: String, val intro: String, val go: String, val pause: String, val resume: String, val back: String, val end: String,
    val metre: String, val metres: String, val front: String, val left: String, val right: String, val away: String,
    val say: String, val quiet: String, val loudly: String, val fast: String, val now: String, val move: String,
    val good: String, val again: String, val nothing: String, val loud: String, val soft: String, val short: String, val long: String,
    val paused: String, val done: String,
    /** spoken before a take: normally, quietly, loudly, quickly, a similar phrase. Without the word: nobody is to copy how a machine says it */
    val ask: List<String>,
    /** spoken, where to go: 1 metre in front, left, right, back turned; 3 metres in front, left, right */
    val places: List<String>,
) {
    companion object {
        private val ALL = mapOf(
            "en" to TrainingTexts("Hello {p}!", "Say “{w}” after each tone. The panel shows you where to stand.", "Start", "Pause", "Go on", "Repeat", "End",
                "1 metre", "3 metres", "in front", "from the left", "from the right", "back to the panel",
                "Say “{w}”", "Say “{w}” quietly", "Say “{w}” loudly", "Say “{w}” quickly", "Speak now", "Go and stand there",
                "Good!", "Once more", "Nothing heard", "Too loud", "Too quiet", "Too short", "Too long", "Paused", "Done! Thank you, {p}.",
                listOf("Say the wake word after the tone", "Say the wake word quietly after the tone", "Say the wake word loudly after the tone", "Say the wake word quickly after the tone", "After the tone, say what the screen shows"),
                listOf("Please stand one metre in front of the panel",
                    "Please move to the left side, one metre from the panel",
                    "Please move to the right side, one metre from the panel",
                    "Please stand one metre in front of the panel and turn your back to it",
                    "Please step back to three metres, right in front of the panel",
                    "Please move to the left side, three metres from the panel",
                    "Please move to the right side, three metres from the panel")),
            "de" to TrainingTexts("Hallo {p}!", "Sag nach jedem Ton „{w}“. Das Panel zeigt dir, wo du stehen sollst.", "Los", "Pause", "Weiter", "Wiederholen", "Beenden",
                "1 Meter", "3 Meter", "frontal", "von links", "von rechts", "Rücken zum Panel",
                "Sag „{w}“", "Sag leise „{w}“", "Sag laut „{w}“", "Sag schnell „{w}“", "Jetzt sprechen", "Stell dich dorthin",
                "Gut!", "Noch einmal", "Nichts gehört", "Zu laut", "Zu leise", "Zu kurz", "Zu lang", "Pause", "Fertig! Danke, {p}.",
                listOf("Sag nach dem Ton das Aktivierungswort", "Sag nach dem Ton leise das Aktivierungswort", "Sag nach dem Ton laut das Aktivierungswort", "Sag nach dem Ton schnell das Aktivierungswort", "Sag nach dem Ton, was auf dem Display steht"),
                listOf("Stell dich bitte einen Meter vor das Panel",
                    "Geh bitte auf die linke Seite, einen Meter vom Panel entfernt",
                    "Geh bitte auf die rechte Seite, einen Meter vom Panel entfernt",
                    "Stell dich bitte einen Meter vor das Panel und dreh ihm den Rücken zu",
                    "Geh bitte zurück, bis du drei Meter vor dem Panel stehst, und schau es an",
                    "Geh bitte auf die linke Seite, drei Meter vom Panel entfernt",
                    "Geh bitte auf die rechte Seite, drei Meter vom Panel entfernt")),
            "fr" to TrainingTexts("Bonjour {p} !", "Dis « {w} » après chaque son. L'écran te montre où te placer.", "Commencer", "Pause", "Continuer", "Répéter", "Terminer",
                "1 mètre", "3 mètres", "de face", "de la gauche", "de la droite", "dos au panneau",
                "Dis « {w} »", "Dis doucement « {w} »", "Dis fort « {w} »", "Dis vite « {w} »", "Parle maintenant", "Place-toi là",
                "Bien !", "Encore une fois", "Rien entendu", "Trop fort", "Trop bas", "Trop court", "Trop long", "En pause", "Terminé ! Merci, {p}.",
                listOf("Après le son, dis le mot d'activation", "Après le son, dis doucement le mot d'activation", "Après le son, dis fort le mot d'activation", "Après le son, dis vite le mot d'activation", "Après le son, dis ce qui est écrit à l'écran"),
                listOf("Place-toi à un mètre devant le panneau",
                    "Va du côté gauche, à un mètre du panneau",
                    "Va du côté droit, à un mètre du panneau",
                    "Place-toi à un mètre devant le panneau et tourne-lui le dos",
                    "Recule jusqu'à trois mètres, face au panneau",
                    "Va du côté gauche, à trois mètres du panneau",
                    "Va du côté droit, à trois mètres du panneau")),
            "es" to TrainingTexts("¡Hola, {p}!", "Di «{w}» después de cada tono. El panel te muestra dónde ponerte.", "Empezar", "Pausa", "Seguir", "Repetir", "Terminar",
                "1 metro", "3 metros", "de frente", "desde la izquierda", "desde la derecha", "de espaldas al panel",
                "Di «{w}»", "Di bajito «{w}»", "Di en voz alta «{w}»", "Di rápido «{w}»", "Habla ahora", "Ponte ahí",
                "¡Bien!", "Otra vez", "No se oyó nada", "Demasiado alto", "Demasiado bajo", "Demasiado corto", "Demasiado largo", "En pausa", "¡Listo! Gracias, {p}.",
                listOf("Después del tono, di la palabra de activación", "Después del tono, di bajito la palabra de activación", "Después del tono, di en voz alta la palabra de activación", "Después del tono, di rápido la palabra de activación", "Después del tono, di lo que pone en la pantalla"),
                listOf("Ponte a un metro delante del panel",
                    "Ve al lado izquierdo, a un metro del panel",
                    "Ve al lado derecho, a un metro del panel",
                    "Ponte a un metro delante del panel y dale la espalda",
                    "Retrocede hasta tres metros, de frente al panel",
                    "Ve al lado izquierdo, a tres metros del panel",
                    "Ve al lado derecho, a tres metros del panel")),
            "it" to TrainingTexts("Ciao {p}!", "Di' “{w}” dopo ogni suono. Il pannello ti mostra dove metterti.", "Inizia", "Pausa", "Continua", "Ripeti", "Termina",
                "1 metro", "3 metri", "di fronte", "da sinistra", "da destra", "spalle al pannello",
                "Di' “{w}”", "Di' piano “{w}”", "Di' forte “{w}”", "Di' veloce “{w}”", "Parla ora", "Mettiti lì",
                "Bene!", "Ancora una volta", "Non ho sentito nulla", "Troppo forte", "Troppo piano", "Troppo corto", "Troppo lungo", "In pausa", "Finito! Grazie, {p}.",
                listOf("Dopo il suono, di' la parola di attivazione", "Dopo il suono, di' piano la parola di attivazione", "Dopo il suono, di' forte la parola di attivazione", "Dopo il suono, di' veloce la parola di attivazione", "Dopo il suono, di' quello che c'è scritto sullo schermo"),
                listOf("Mettiti a un metro davanti al pannello",
                    "Vai sul lato sinistro, a un metro dal pannello",
                    "Vai sul lato destro, a un metro dal pannello",
                    "Mettiti a un metro davanti al pannello e voltagli le spalle",
                    "Vai indietro fino a tre metri, di fronte al pannello",
                    "Vai sul lato sinistro, a tre metri dal pannello",
                    "Vai sul lato destro, a tre metri dal pannello")),
            "nl" to TrainingTexts("Hallo {p}!", "Zeg na elke toon “{w}”. Het paneel laat zien waar je moet staan.", "Start", "Pauze", "Verder", "Herhalen", "Stoppen",
                "1 meter", "3 meter", "recht ervoor", "van links", "van rechts", "rug naar het paneel",
                "Zeg “{w}”", "Zeg zacht “{w}”", "Zeg hard “{w}”", "Zeg snel “{w}”", "Spreek nu", "Ga daar staan",
                "Goed!", "Nog een keer", "Niets gehoord", "Te hard", "Te zacht", "Te kort", "Te lang", "Pauze", "Klaar! Dank je, {p}.",
                listOf("Zeg na de toon het activeringswoord", "Zeg na de toon zacht het activeringswoord", "Zeg na de toon hard het activeringswoord", "Zeg na de toon snel het activeringswoord", "Zeg na de toon wat er op het scherm staat"),
                listOf("Ga één meter voor het paneel staan",
                    "Ga naar de linkerkant, op één meter van het paneel",
                    "Ga naar de rechterkant, op één meter van het paneel",
                    "Ga één meter voor het paneel staan met je rug ernaartoe",
                    "Ga achteruit tot drie meter, recht voor het paneel",
                    "Ga naar de linkerkant, op drie meter van het paneel",
                    "Ga naar de rechterkant, op drie meter van het paneel")),
            "pt" to TrainingTexts("Olá, {p}!", "Diz “{w}” depois de cada som. O painel mostra onde deves ficar.", "Começar", "Pausa", "Continuar", "Repetir", "Terminar",
                "1 metro", "3 metros", "de frente", "da esquerda", "da direita", "de costas para o painel",
                "Diz “{w}”", "Diz baixinho “{w}”", "Diz alto “{w}”", "Diz depressa “{w}”", "Fala agora", "Coloca-te ali",
                "Muito bem!", "Mais uma vez", "Nada ouvido", "Alto demais", "Baixo demais", "Curto demais", "Longo demais", "Em pausa", "Pronto! Obrigado, {p}.",
                listOf("Depois do som, diz a palavra de ativação", "Depois do som, diz baixinho a palavra de ativação", "Depois do som, diz alto a palavra de ativação", "Depois do som, diz depressa a palavra de ativação", "Depois do som, diz o que está escrito no ecrã"),
                listOf("Coloca-te a um metro em frente ao painel",
                    "Vai para o lado esquerdo, a um metro do painel",
                    "Vai para o lado direito, a um metro do painel",
                    "Coloca-te a um metro em frente ao painel e vira-lhe as costas",
                    "Recua até três metros, de frente para o painel",
                    "Vai para o lado esquerdo, a três metros do painel",
                    "Vai para o lado direito, a três metros do painel")),
            "pl" to TrainingTexts("Cześć, {p}!", "Po każdym dźwięku powiedz „{w}”. Panel pokaże, gdzie stanąć.", "Start", "Pauza", "Dalej", "Powtórz", "Zakończ",
                "1 metr", "3 metry", "na wprost", "z lewej", "z prawej", "tyłem do panelu",
                "Powiedz „{w}”", "Powiedz cicho „{w}”", "Powiedz głośno „{w}”", "Powiedz szybko „{w}”", "Mów teraz", "Stań tam",
                "Dobrze!", "Jeszcze raz", "Nic nie słychać", "Za głośno", "Za cicho", "Za krótko", "Za długo", "Pauza", "Gotowe! Dziękuję, {p}.",
                listOf("Po dźwięku powiedz słowo aktywujące", "Po dźwięku powiedz cicho słowo aktywujące", "Po dźwięku powiedz głośno słowo aktywujące", "Po dźwięku powiedz szybko słowo aktywujące", "Po dźwięku powiedz to, co widać na ekranie"),
                listOf("Stań metr przed panelem",
                    "Przejdź na lewą stronę, metr od panelu",
                    "Przejdź na prawą stronę, metr od panelu",
                    "Stań metr przed panelem, tyłem do niego",
                    "Cofnij się na trzy metry, na wprost panelu",
                    "Przejdź na lewą stronę, trzy metry od panelu",
                    "Przejdź na prawą stronę, trzy metry od panelu")),
        )

        fun language(): String = PanelConfig.language.value.substringBefore('-').substringBefore('_').takeIf { it in ALL } ?: "en"
        fun of(language: String): TrainingTexts = ALL.getValue(language)
        fun now(): TrainingTexts = of(language())
    }

    fun where(t: Take) = (if (t.place == Take.Place.NEAR) metre else metres) + " · " +
        when (t.side) { Take.Side.FRONT -> front; Take.Side.LEFT -> left; Take.Side.RIGHT -> right; Take.Side.AWAY -> away }

    fun what(t: Take) = when {
        t.style == Take.Style.QUIET -> quiet
        t.style == Take.Style.LOUD -> loudly
        t.style == Take.Style.FAST -> fast
        else -> say
    }.replace("{w}", t.text.replace(' ', '\u00A0'))   // the phrase in one line

    /** Spoken before a take: where to go ([moved]: elsewhere than before), then what to say and how. */
    fun prompt(t: Take, moved: Boolean): String {
// the phrases: from where they stand, one metre in front
        val where = if (moved) places[(if (t.place == Take.Place.FAR) 4 else 0) + t.side.ordinal] + ". " else ""
val how = when {
                t.kind == Take.Kind.SIMILAR -> ask[4]
            else -> ask[t.style.ordinal]
        }
        return plain("$where$how.")
    }

    /** Without what a voice may stumble over. */
    fun plain(s: String) = s.replace(Regex("[„“”«»]"), "").replace('\u00A0', ' ').replace(Regex(" {2,}"), " ").replace(" .", ".").trim()

    fun why(p: TakeCheck.Problem) = when (p) {
        TakeCheck.Problem.NOTHING -> nothing; TakeCheck.Problem.LOUD -> loud; TakeCheck.Problem.QUIET -> soft
        TakeCheck.Problem.SHORT -> short; TakeCheck.Problem.LONG -> long
    }
}
