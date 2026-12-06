package app.drivr.voice

import java.text.Normalizer

/** What the driver can ask for after "Hey Drivr". */
enum class VoiceCommand {
  MUTE,
  UNMUTE,
  AVOID_TOLLS,
  AVOID_MOTORWAYS,
  FASTER_ROUTE,
  GO_HOME,
  GO_WORK,
  FIND_FUEL,
  FIND_CHARGING,
  FIND_PARKING,
  FIND_FOOD,
  FIND_COFFEE,
  /** Rest area, services, toilets. */
  FIND_REST,
  /** "Add a stop": asks what kind (fuel, charging, food, parking). */
  ADD_A_STOP,
  /** "The second one": picks a result from the list Drivr just read out ([Heard.pick]). */
  PICK,
  /** "Add it", "add the second one": adds the offered (or picked) place as a stop. */
  ADD_STOP,
  /** "Drive there": goes straight to the offered (or picked) place instead. */
  DRIVE_THERE,
  /** "More": reads the next few results. */
  MORE,
  /** "Skip the stop": drops the next stop of the trip. */
  SKIP_STOP,
  /** "Navigate to …": asks where, then listens to a free answer (any address or place name). */
  DESTINATION,
  SHARE_ETA,
  STOP_NAVIGATION,
  ETA,
  NEXT_TURN,
  TRAFFIC_AHEAD,
  /** Answers a question on screen: end the trip, take the faster route, go with the route choice. */
  YES,
  NO,
  /** "Never mind": close the listening card. */
  CANCEL,
  HELP,
}

/** What one recognised utterance means. */
data class Heard(
    /** The wake phrase was in it. */
    val woke: Boolean,
    /** The command in it (after the wake phrase, if there was one), or null. */
    val command: VoiceCommand?,
    /** The words after the wake phrase, normalised (for "I heard …" on screen). */
    val rest: String,
    /** A result number in it ("the second one" → 2), 1-based, or null. */
    val pick: Int? = null,
)

/**
 * Wake phrases and commands per language, and the parser for what the recogniser heard.
 *
 * The phrases are written the way the language spells them (accents, ß, apostrophes) because they
 * also become the recogniser's grammar, which has to use the speech model's own words. Matching
 * ignores case, accents and punctuation, and allows extra words in between ("avoid the tolls
 * please" still matches "avoid tolls").
 */
class CommandGrammar(
    /** Greeting words before "Drivr": "hey", "hé", "oye" … */
    val greetings: List<String>,
    baseCommands: Map<VoiceCommand, List<String>>,
    /**
     * How to say a result number, per number from 1: "first", "the first one", "number one" …
     * Together they are the phrases of [VoiceCommand.PICK]; inside another command ("add the
     * second one") they give [Heard.pick].
     */
    val picks: List<List<String>>,
) {
  val commands: Map<VoiceCommand, List<String>> = baseCommands + (VoiceCommand.PICK to picks.flatten())
  /** How "Drivr" can come out of a recogniser that has never heard the word. */
  private val names = listOf("drivr", "driver", "drivers", "draiver", "dráiver", "driveur", "drijver")
  private val nameKeys = names.map(::normalise).toSet()
  private val greetingKeys = (greetings + COMMON_GREETINGS).map(::normalise).toSet()
  private val commandKeys = commands.mapValues { (_, phrases) -> phrases.map { normalise(it).split(' ') } }
  private val pickKeys = picks.map { forms -> forms.map { normalise(it).split(' ') } }

  /** Phrases for the speech engine: wake phrases, commands, and wake phrase + command in one go. */
  fun recogniserPhrases(): List<String> {
    val wakes = wakePhrases()
    val cmds = commands.values.flatten()
    // "Add the second one", "de tweede toevoegen": an action with a number, both ways round.
    val actions = (commands[VoiceCommand.ADD_STOP].orEmpty().take(4) + commands[VoiceCommand.DRIVE_THERE].orEmpty().take(2))
    val numbered = actions.flatMap { a -> picks.flatMap { it.take(3) }.flatMap { p -> listOf("$a $p", "$p $a") } }
    return (wakes + cmds + numbered + wakes.take(3).flatMap { w -> cmds.map { "$w $it" } }).distinct()
  }

  /** "hey driver", "hé driver" … in this language, plus the English ones everybody uses. */
  fun wakePhrases(): List<String> =
      (greetings + COMMON_GREETINGS).distinct().flatMap { g -> listOf("$g driver", "$g drivr") } + listOf("drivr")

  fun parse(text: String): Heard {
    val words = normalise(text).split(' ').filter { it.isNotEmpty() }
    val wakeEnd = wakeEnd(words)
    val rest = if (wakeEnd >= 0) words.drop(wakeEnd) else words
    val pick = pick(rest)
    var command = command(rest)
    if (pick != null) {
      // "Add the third one": the number phrase is longer than "add", but the action is what counts.
      val action = command(rest, skip = VoiceCommand.PICK)
      if (action in NUMBERED_ACTIONS) command = action
      // "Add the second stop" is adding result 2, not "add a stop".
      if (command == VoiceCommand.ADD_A_STOP) command = VoiceCommand.ADD_STOP
    }
    return Heard(woke = wakeEnd >= 0, command = command, rest = rest.joinToString(" "), pick = pick)
  }

  /** The result number in [words] (1-based): the longest number phrase that appears as is. */
  fun pick(words: List<String>): Int? {
    var best: Int? = null
    var bestLen = 0
    pickKeys.forEachIndexed { i, forms ->
      for (f in forms) {
        if (f.size > bestLen && containsRun(words, f)) {
          best = i + 1
          bestLen = f.size
        }
      }
    }
    return best
  }

  private fun containsRun(words: List<String>, run: List<String>): Boolean =
      run.isNotEmpty() && (0..words.size - run.size).any { s -> run.indices.all { words[s + it] == run[it] } }

  /**
   * Index just after the wake phrase, or -1. Needs a greeting right before the name ("hey
   * driver"), so the word "driver" in a song or a sentence doesn't wake Drivr; "drivr" itself is
   * not a word anyone says by accident.
   */
  private fun wakeEnd(words: List<String>): Int {
    for (i in words.indices) {
      val w = words[i]
      if (w == "drivr") return i + 1
      if (w in nameKeys && i > 0 && words[i - 1] in greetingKeys) return i + 1
    }
    return -1
  }

  /** The command whose phrase fits best: all its words in order, the longest phrase wins. */
  fun command(words: List<String>, skip: VoiceCommand? = null): VoiceCommand? {
    if (words.isEmpty()) return null
    var best: VoiceCommand? = null
    var bestLen = 0
    for ((cmd, phrases) in commandKeys) {
      if (cmd == skip) continue
      for (p in phrases) {
        if (p.size > bestLen && isSubsequence(p, words)) {
          best = cmd
          bestLen = p.size
        }
      }
    }
    return best
  }

  private fun isSubsequence(phrase: List<String>, words: List<String>): Boolean {
    var i = 0
    for (w in words) if (i < phrase.size && w == phrase[i]) i++
    return i == phrase.size
  }

  companion object {
    /** Said in every language: "Hey Drivr" is the name, "hey" travels. */
    private val COMMON_GREETINGS = listOf("hey", "hi", "hee", "ok", "okay")

    /** Commands that can carry a result number: "add the second one", "drive to the first". */
    private val NUMBERED_ACTIONS = setOf(VoiceCommand.ADD_STOP, VoiceCommand.ADD_A_STOP, VoiceCommand.DRIVE_THERE)

    /** Lower case, no accents, apostrophes and punctuation as spaces, single spaces. */
    fun normalise(text: String): String =
        Normalizer.normalize(text.lowercase().replace("ß", "ss"), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    /** The grammar for an app language tag ("nl", "de" …); English for anything else. */
    fun forLanguage(tag: String): CommandGrammar =
        when (tag.substringBefore('-').lowercase()) {
          "nl" -> DUTCH
          "de" -> GERMAN
          "fr" -> FRENCH
          "es" -> SPANISH
          else -> ENGLISH
        }

    val ENGLISH =
        CommandGrammar(
            greetings = listOf("hey", "hi", "hello", "okay"),
            baseCommands =
                mapOf(
                    VoiceCommand.MUTE to listOf("mute", "voice off", "sound off", "be quiet", "stop talking", "quiet"),
                    VoiceCommand.UNMUTE to listOf("unmute", "voice on", "sound on", "speak again", "turn the voice on"),
                    VoiceCommand.AVOID_TOLLS to listOf("avoid tolls", "avoid toll roads", "no tolls", "no toll roads"),
                    VoiceCommand.AVOID_MOTORWAYS to listOf("avoid motorways", "avoid highways", "no motorways", "no highways"),
                    VoiceCommand.FASTER_ROUTE to listOf("faster route", "a faster way", "alternative route", "other route", "alternatives", "is there a faster route"),
                    VoiceCommand.GO_HOME to listOf("go home", "take me home", "drive home", "navigate home", "home"),
                    VoiceCommand.GO_WORK to listOf("go to work", "take me to work", "drive to work", "navigate to work", "work"),
                    VoiceCommand.FIND_FUEL to listOf("fuel", "petrol", "gas station", "petrol station", "find fuel", "find a gas station"),
                    VoiceCommand.FIND_CHARGING to listOf("charging", "charger", "charging station", "find a charger"),
                    VoiceCommand.FIND_PARKING to listOf("parking", "find parking", "where can i park", "car park"),
                    VoiceCommand.FIND_FOOD to listOf("food", "something to eat", "restaurant", "find food", "i'm hungry"),
                    VoiceCommand.FIND_COFFEE to listOf("coffee", "a coffee", "find coffee", "cafe"),
                    VoiceCommand.FIND_REST to listOf("rest area", "rest stop", "services", "toilet", "a toilet", "restroom"),
                    VoiceCommand.ADD_A_STOP to listOf("add a stop", "add stop", "make a stop", "i need a stop"),
                    VoiceCommand.ADD_STOP to listOf("add", "add it", "add that one", "add this one", "add as stop", "add as a stop"),
                    VoiceCommand.DRIVE_THERE to listOf("drive there", "go there", "take me there", "navigate there"),
                    VoiceCommand.MORE to listOf("more", "more results", "next ones", "other ones", "something else"),
                    VoiceCommand.SKIP_STOP to listOf("skip stop", "skip the stop", "remove stop", "remove the stop", "skip the next stop"),
                    VoiceCommand.DESTINATION to listOf("navigate to", "drive to", "take me to", "search", "find a place", "new destination", "search for an address"),
                    VoiceCommand.SHARE_ETA to listOf("share eta", "share my eta", "share arrival time", "share my arrival time", "send my eta"),
                    VoiceCommand.STOP_NAVIGATION to listOf("stop navigation", "stop navigating", "end trip", "end the trip", "stop the route", "cancel the route", "end navigation"),
                    VoiceCommand.ETA to listOf("eta", "what's my eta", "what is my eta", "when do i arrive", "when will i arrive", "arrival time", "how long", "how far"),
                    VoiceCommand.NEXT_TURN to listOf("next turn", "where do i turn", "what's next", "what is next", "next instruction", "repeat"),
                    VoiceCommand.TRAFFIC_AHEAD to listOf("traffic", "traffic ahead", "any traffic", "how is the traffic", "traffic jams", "jams", "checks", "any checks"),
                    VoiceCommand.YES to listOf("yes", "yeah", "yep", "sure", "do it", "switch", "go"),
                    VoiceCommand.NO to listOf("no", "nope", "keep", "keep my route", "keep the route", "cancel"),
                    VoiceCommand.CANCEL to listOf("never mind", "nothing", "forget it"),
                    VoiceCommand.HELP to listOf("help", "what can i say"),
                ),
            picks =
                listOf(
                    listOf("first", "the first", "the first one", "number one"),
                    listOf("second", "the second", "the second one", "number two"),
                    listOf("third", "the third", "the third one", "number three"),
                    listOf("fourth", "the fourth", "the fourth one", "number four"),
                    listOf("fifth", "the fifth", "the fifth one", "number five"),
                    listOf("sixth", "the sixth", "the sixth one", "number six"),
                ),
        )

    val DUTCH =
        CommandGrammar(
            greetings = listOf("hé", "hee", "hey", "hoi", "hai", "oké"),
            baseCommands =
                mapOf(
                    VoiceCommand.MUTE to listOf("stil", "stilte", "geluid uit", "spraak uit", "stem uit", "stop met praten"),
                    VoiceCommand.UNMUTE to listOf("geluid aan", "spraak aan", "stem aan", "praat weer"),
                    VoiceCommand.AVOID_TOLLS to listOf("vermijd tol", "vermijd tolwegen", "geen tol", "geen tolwegen", "tolwegen vermijden"),
                    VoiceCommand.AVOID_MOTORWAYS to listOf("vermijd snelwegen", "vermijd de snelweg", "geen snelwegen", "geen snelweg", "snelwegen vermijden"),
                    VoiceCommand.FASTER_ROUTE to listOf("snellere route", "andere route", "alternatieve route", "alternatieven", "is er een snellere route"),
                    VoiceCommand.GO_HOME to listOf("naar huis", "rij naar huis", "navigeer naar huis", "breng me naar huis"),
                    VoiceCommand.GO_WORK to listOf("naar werk", "naar het werk", "naar mijn werk", "rij naar mijn werk", "naar kantoor"),
                    VoiceCommand.FIND_FUEL to listOf("tankstation", "tanken", "benzine", "brandstof", "zoek een tankstation"),
                    VoiceCommand.FIND_CHARGING to listOf("laadpaal", "laadstation", "opladen", "laden", "zoek een laadpaal"),
                    VoiceCommand.FIND_PARKING to listOf("parkeren", "parkeerplaats", "parkeergarage", "waar kan ik parkeren"),
                    VoiceCommand.FIND_FOOD to listOf("eten", "iets eten", "restaurant", "zoek een restaurant", "ik heb honger"),
                    VoiceCommand.FIND_COFFEE to listOf("koffie", "kop koffie", "zoek koffie", "café"),
                    VoiceCommand.FIND_REST to listOf("rustplaats", "verzorgingsplaats", "wc", "toilet", "een toilet"),
                    VoiceCommand.ADD_A_STOP to listOf("stop toevoegen", "tussenstop", "een tussenstop", "voeg een stop toe", "ik wil stoppen"),
                    VoiceCommand.ADD_STOP to listOf("toevoegen", "voeg toe", "voeg die toe", "die toevoegen", "deze toevoegen", "als tussenstop"),
                    VoiceCommand.DRIVE_THERE to listOf("rij erheen", "rij daarheen", "ga daarheen", "navigeer erheen", "breng me erheen"),
                    VoiceCommand.MORE to listOf("meer", "volgende", "de volgende", "andere", "meer resultaten"),
                    VoiceCommand.SKIP_STOP to listOf("stop overslaan", "sla de stop over", "tussenstop overslaan", "verwijder de stop", "stop verwijderen"),
                    VoiceCommand.DESTINATION to listOf("navigeer naar", "rij naar", "breng me naar", "zoek", "zoek een adres", "nieuwe bestemming", "zoek een plaats"),
                    VoiceCommand.SHARE_ETA to listOf("deel aankomsttijd", "deel mijn aankomsttijd", "aankomsttijd delen", "deel eta"),
                    VoiceCommand.STOP_NAVIGATION to listOf("stop navigatie", "stop de navigatie", "stop de route", "stop de rit", "rit beëindigen", "beëindig de rit", "stoppen met navigeren"),
                    VoiceCommand.ETA to listOf("hoe laat ben ik er", "wanneer ben ik er", "aankomsttijd", "hoe lang nog", "hoe ver nog", "hoe lang duurt het nog"),
                    VoiceCommand.NEXT_TURN to listOf("volgende afslag", "waar moet ik heen", "wat is de volgende", "volgende instructie", "herhaal"),
                    VoiceCommand.TRAFFIC_AHEAD to listOf("verkeer", "file", "files", "is er file", "hoe is het verkeer", "controles", "zijn er controles"),
                    VoiceCommand.YES to listOf("ja", "jawel", "doe maar", "oké", "prima", "wissel", "rijden"),
                    VoiceCommand.NO to listOf("nee", "houden", "huidige route", "deze route houden"),
                    VoiceCommand.CANCEL to listOf("laat maar", "laat maar zitten", "niks", "vergeet het"),
                    VoiceCommand.HELP to listOf("help", "wat kan ik zeggen"),
                ),
            picks =
                listOf(
                    listOf("eerste", "de eerste", "nummer een", "nummer één"),
                    listOf("tweede", "de tweede", "nummer twee", "twee"),
                    listOf("derde", "de derde", "nummer drie", "drie"),
                    listOf("vierde", "de vierde", "nummer vier", "vier"),
                    listOf("vijfde", "de vijfde", "nummer vijf", "vijf"),
                    listOf("zesde", "de zesde", "nummer zes", "zes"),
                ),
        )

    val GERMAN =
        CommandGrammar(
            greetings = listOf("hey", "hei", "hallo", "okay"),
            baseCommands =
                mapOf(
                    VoiceCommand.MUTE to listOf("stumm", "ton aus", "sprache aus", "ruhe", "leise"),
                    VoiceCommand.UNMUTE to listOf("ton an", "ton ein", "sprache an", "sprache ein", "wieder sprechen"),
                    VoiceCommand.AVOID_TOLLS to listOf("maut vermeiden", "keine maut", "mautstraßen vermeiden", "ohne maut"),
                    VoiceCommand.AVOID_MOTORWAYS to listOf("autobahn vermeiden", "autobahnen vermeiden", "keine autobahn", "ohne autobahn"),
                    VoiceCommand.FASTER_ROUTE to listOf("schnellere route", "andere route", "alternative route", "alternativen", "gibt es eine schnellere route"),
                    VoiceCommand.GO_HOME to listOf("nach hause", "fahr nach hause", "navigiere nach hause", "bring mich nach hause"),
                    VoiceCommand.GO_WORK to listOf("zur arbeit", "fahr zur arbeit", "navigiere zur arbeit", "ins büro"),
                    VoiceCommand.FIND_FUEL to listOf("tankstelle", "tanken", "benzin", "sprit", "finde eine tankstelle"),
                    VoiceCommand.FIND_CHARGING to listOf("ladestation", "ladesäule", "laden", "aufladen"),
                    VoiceCommand.FIND_PARKING to listOf("parkplatz", "parken", "parkhaus", "wo kann ich parken"),
                    VoiceCommand.FIND_FOOD to listOf("essen", "etwas essen", "restaurant", "ich habe hunger"),
                    VoiceCommand.FIND_COFFEE to listOf("kaffee", "einen kaffee", "café"),
                    VoiceCommand.FIND_REST to listOf("rastplatz", "raststätte", "toilette", "eine toilette"),
                    VoiceCommand.ADD_A_STOP to listOf("stopp hinzufügen", "zwischenstopp", "einen zwischenstopp", "ich will anhalten"),
                    VoiceCommand.ADD_STOP to listOf("hinzufügen", "füge hinzu", "den hinzufügen", "als zwischenstopp"),
                    VoiceCommand.DRIVE_THERE to listOf("fahr dorthin", "fahr hin", "dorthin fahren", "navigiere dorthin"),
                    VoiceCommand.MORE to listOf("mehr", "weitere", "die nächsten", "andere"),
                    VoiceCommand.SKIP_STOP to listOf("stopp überspringen", "zwischenstopp überspringen", "stopp entfernen", "zwischenstopp entfernen"),
                    VoiceCommand.DESTINATION to listOf("navigiere zu", "fahr zu", "bring mich zu", "suche", "neues ziel", "adresse suchen"),
                    VoiceCommand.SHARE_ETA to listOf("ankunftszeit teilen", "ankunft teilen", "teile meine ankunftszeit"),
                    VoiceCommand.STOP_NAVIGATION to listOf("navigation beenden", "navigation stoppen", "fahrt beenden", "route beenden", "beende die navigation"),
                    VoiceCommand.ETA to listOf("wann bin ich da", "wann komme ich an", "ankunftszeit", "wie lange noch", "wie weit noch"),
                    VoiceCommand.NEXT_TURN to listOf("nächste abbiegung", "wo muss ich hin", "was kommt als nächstes", "nächste anweisung", "wiederholen"),
                    VoiceCommand.TRAFFIC_AHEAD to listOf("verkehr", "stau", "staus", "gibt es stau", "wie ist der verkehr", "kontrollen", "gibt es kontrollen"),
                    VoiceCommand.YES to listOf("ja", "jawohl", "genau", "mach das", "wechseln", "los"),
                    VoiceCommand.NO to listOf("nein", "behalten", "aktuelle route", "route behalten"),
                    VoiceCommand.CANCEL to listOf("vergiss es", "egal", "nichts"),
                    VoiceCommand.HELP to listOf("hilfe", "was kann ich sagen"),
                ),
            picks =
                listOf(
                    listOf("erste", "den ersten", "die erste", "nummer eins"),
                    listOf("zweite", "den zweiten", "die zweite", "nummer zwei"),
                    listOf("dritte", "den dritten", "die dritte", "nummer drei"),
                    listOf("vierte", "den vierten", "die vierte", "nummer vier"),
                    listOf("fünfte", "den fünften", "die fünfte", "nummer fünf"),
                    listOf("sechste", "den sechsten", "die sechste", "nummer sechs"),
                ),
        )

    val FRENCH =
        CommandGrammar(
            greetings = listOf("hé", "eh", "salut", "ok"),
            baseCommands =
                mapOf(
                    VoiceCommand.MUTE to listOf("silence", "couper le son", "coupe le son", "voix désactivée", "tais toi"),
                    VoiceCommand.UNMUTE to listOf("remettre le son", "remets le son", "réactiver la voix", "voix activée"),
                    VoiceCommand.AVOID_TOLLS to listOf("éviter les péages", "évite les péages", "sans péage", "pas de péage"),
                    VoiceCommand.AVOID_MOTORWAYS to listOf("éviter les autoroutes", "évite les autoroutes", "sans autoroute", "pas d'autoroute"),
                    VoiceCommand.FASTER_ROUTE to listOf("itinéraire plus rapide", "route plus rapide", "autre itinéraire", "itinéraire bis", "alternatives"),
                    VoiceCommand.GO_HOME to listOf("à la maison", "rentrer à la maison", "rentre à la maison", "chez moi", "on rentre"),
                    VoiceCommand.GO_WORK to listOf("au travail", "aller au travail", "va au travail", "au bureau"),
                    VoiceCommand.FIND_FUEL to listOf("station service", "essence", "carburant", "faire le plein"),
                    VoiceCommand.FIND_CHARGING to listOf("borne de recharge", "recharge", "recharger", "borne"),
                    VoiceCommand.FIND_PARKING to listOf("parking", "se garer", "stationnement", "où me garer"),
                    VoiceCommand.FIND_FOOD to listOf("manger", "restaurant", "quelque chose à manger", "j'ai faim"),
                    VoiceCommand.FIND_COFFEE to listOf("café", "un café"),
                    VoiceCommand.FIND_REST to listOf("aire de repos", "aire de service", "toilettes"),
                    VoiceCommand.ADD_A_STOP to listOf("ajouter un arrêt", "ajoute un arrêt", "faire une pause", "un arrêt"),
                    VoiceCommand.ADD_STOP to listOf("ajouter", "ajoute", "ajoute le", "ajoute la", "comme étape"),
                    VoiceCommand.DRIVE_THERE to listOf("vas y directement", "aller là bas", "emmène moi là bas", "y aller"),
                    VoiceCommand.MORE to listOf("plus", "d'autres", "les suivants", "autres résultats"),
                    VoiceCommand.SKIP_STOP to listOf("passer l'arrêt", "sauter l'arrêt", "supprimer l'arrêt", "enlève l'arrêt"),
                    VoiceCommand.DESTINATION to listOf("aller à", "emmène moi à", "navigue vers", "chercher", "nouvelle destination", "chercher une adresse"),
                    VoiceCommand.SHARE_ETA to listOf("partager l'heure d'arrivée", "partage mon heure d'arrivée", "partager mon arrivée"),
                    VoiceCommand.STOP_NAVIGATION to listOf("arrêter la navigation", "arrête la navigation", "terminer le trajet", "fin du trajet", "arrêter le guidage"),
                    VoiceCommand.ETA to listOf("heure d'arrivée", "quand est-ce que j'arrive", "à quelle heure j'arrive", "combien de temps", "c'est encore loin"),
                    VoiceCommand.NEXT_TURN to listOf("prochaine direction", "prochain virage", "où dois-je tourner", "et ensuite", "répète"),
                    VoiceCommand.TRAFFIC_AHEAD to listOf("trafic", "circulation", "bouchons", "embouteillages", "contrôles", "il y a des bouchons"),
                    VoiceCommand.YES to listOf("oui", "d'accord", "vas-y", "changer", "ouais"),
                    VoiceCommand.NO to listOf("non", "garder", "garder l'itinéraire", "garde l'itinéraire"),
                    VoiceCommand.CANCEL to listOf("laisse tomber", "rien", "oublie"),
                    VoiceCommand.HELP to listOf("aide", "que puis-je dire", "qu'est-ce que je peux dire"),
                ),
            picks =
                listOf(
                    listOf("premier", "le premier", "la première", "numéro un"),
                    listOf("deuxième", "le deuxième", "la deuxième", "numéro deux"),
                    listOf("troisième", "le troisième", "la troisième", "numéro trois"),
                    listOf("quatrième", "le quatrième", "la quatrième", "numéro quatre"),
                    listOf("cinquième", "le cinquième", "la cinquième", "numéro cinq"),
                    listOf("sixième", "le sixième", "la sixième", "numéro six"),
                ),
        )

    val SPANISH =
        CommandGrammar(
            greetings = listOf("oye", "ey", "hola"),
            baseCommands =
                mapOf(
                    VoiceCommand.MUTE to listOf("silencio", "silenciar", "quitar el sonido", "voz desactivada", "cállate"),
                    VoiceCommand.UNMUTE to listOf("activar voz", "activar la voz", "activar el sonido", "voz activada"),
                    VoiceCommand.AVOID_TOLLS to listOf("evitar peajes", "evita los peajes", "sin peajes", "evitar los peajes"),
                    VoiceCommand.AVOID_MOTORWAYS to listOf("evitar autopistas", "evita las autopistas", "sin autopistas", "evitar las autopistas"),
                    VoiceCommand.FASTER_ROUTE to listOf("ruta más rápida", "otra ruta", "ruta alternativa", "alternativas", "hay una ruta más rápida"),
                    VoiceCommand.GO_HOME to listOf("a casa", "llévame a casa", "ir a casa", "vamos a casa"),
                    VoiceCommand.GO_WORK to listOf("al trabajo", "llévame al trabajo", "ir al trabajo", "a la oficina"),
                    VoiceCommand.FIND_FUEL to listOf("gasolinera", "gasolina", "combustible", "repostar"),
                    VoiceCommand.FIND_CHARGING to listOf("punto de carga", "cargador", "estación de carga", "cargar el coche"),
                    VoiceCommand.FIND_PARKING to listOf("aparcamiento", "aparcar", "parking", "dónde aparco"),
                    VoiceCommand.FIND_FOOD to listOf("comida", "comer", "restaurante", "tengo hambre"),
                    VoiceCommand.FIND_COFFEE to listOf("café", "un café", "cafetería"),
                    VoiceCommand.FIND_REST to listOf("área de descanso", "área de servicio", "baño", "aseos"),
                    VoiceCommand.ADD_A_STOP to listOf("añadir parada", "añade una parada", "hacer una parada", "una parada"),
                    VoiceCommand.ADD_STOP to listOf("añadir", "añádelo", "añádela", "añade", "como parada"),
                    VoiceCommand.DRIVE_THERE to listOf("ir allí", "llévame allí", "vamos allí", "navegar allí"),
                    VoiceCommand.MORE to listOf("más", "más resultados", "los siguientes", "otros"),
                    VoiceCommand.SKIP_STOP to listOf("saltar la parada", "quitar la parada", "omitir la parada", "eliminar la parada"),
                    VoiceCommand.DESTINATION to listOf("navegar a", "llévame a", "ir a", "buscar", "nuevo destino", "buscar una dirección"),
                    VoiceCommand.SHARE_ETA to listOf("compartir hora de llegada", "compartir la hora de llegada", "comparte mi llegada", "compartir llegada"),
                    VoiceCommand.STOP_NAVIGATION to listOf("detener navegación", "detener la navegación", "terminar viaje", "terminar el viaje", "parar la ruta", "finalizar viaje"),
                    VoiceCommand.ETA to listOf("hora de llegada", "cuándo llego", "a qué hora llego", "cuánto falta", "cuánto queda"),
                    VoiceCommand.NEXT_TURN to listOf("próximo giro", "siguiente giro", "dónde giro", "siguiente instrucción", "repite"),
                    VoiceCommand.TRAFFIC_AHEAD to listOf("tráfico", "atasco", "atascos", "hay tráfico", "controles", "hay controles"),
                    VoiceCommand.YES to listOf("sí", "claro", "de acuerdo", "cambiar", "vamos"),
                    VoiceCommand.NO to listOf("no", "mantener", "mantener la ruta", "quedarme con esta ruta"),
                    VoiceCommand.CANCEL to listOf("olvídalo", "nada", "da igual"),
                    VoiceCommand.HELP to listOf("ayuda", "qué puedo decir"),
                ),
            picks =
                listOf(
                    listOf("primero", "el primero", "la primera", "número uno"),
                    listOf("segundo", "el segundo", "la segunda", "número dos"),
                    listOf("tercero", "el tercero", "la tercera", "número tres"),
                    listOf("cuarto", "el cuarto", "la cuarta", "número cuatro"),
                    listOf("quinto", "el quinto", "la quinta", "número cinco"),
                    listOf("sexto", "el sexto", "la sexta", "número seis"),
                ),
        )
  }
}
