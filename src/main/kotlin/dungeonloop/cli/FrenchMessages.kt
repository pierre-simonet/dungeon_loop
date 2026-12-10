package dungeonloop.cli

import dungeonloop.i18n.Language
import java.nio.file.Path

/**
 * The French menus. The player is addressed as « vous »; command names stay as they are (/help, /state...).
 * Straight apostrophes and plain spaces before ":" so the text prints on every console code page.
 */
object FrenchMessages : Messages {
    override fun languageName(language: Language) = when (language) {
        Language.EN -> "anglais"
        Language.FR -> "français"
    }

    // ---- REPL ------------------------------------------------------------------------------------
    override fun questLine(goal: String) = "Quête : $goal"
    override fun noApiKey(variable: String, file: Path) = "Pas de clé d'API : définissez $variable ou mettez-la dans $file."
    override val noApiKeyEffect = "Les commandes fonctionnent, mais le Maître du jeu ne peut pas répondre."
    override fun introHint(engine: String, traceFile: Path) =
        "Moteur : $engine (/engine pour changer). Tapez /help pour les commandes. Trace : $traceFile"
    override fun internalError(type: String, message: String?) = "Erreur interne : $type : $message"
    override fun routerAnswered(route: String) = "($route : réponse du routeur, sans tour du Maître du jeu)"
    override fun turnAborted(reason: String) = "[tour interrompu : $reason]"
    override val narrationCorrected = "(narration corrigée après la vérification de l'arbitre des règles)"
    override val questComplete = "*** QUÊTE ACCOMPLIE ***"
    override val youDied = "*** VOUS AVEZ PÉRI ***"
    override val adventureOver = "L'aventure est terminée. /state pour la revoir, /quit pour quitter."
    override fun farewell(traceFile: Path) = "Trace enregistrée dans $traceFile. Adieu !"

    // ---- commands --------------------------------------------------------------------------------
    override val help = """
        |Décrivez librement ce que fait votre personnage : « Je me faufile derrière le gobelin », « J'ouvre le coffre ».
        |Chaque ligne est un tour de la boucle d'agent du Maître du jeu.
        |
        |Commandes :
        |  /new <thème>               forger une nouvelle aventure (un workflow d'appels au LLM), puis y jouer
        |  /load [nom]                lister les aventures enregistrées, ou en lancer une (« sample » = l'aventure intégrée)
        |  /help                      cette aide
        |  /state                     l'état du jeu, tel que le domaine le connaît
        |  /stats                     tokens, coût et appels par composant
        |  /trace off|summary|full    niveau de détail de la trace (full affiche aussi les messages envoyés)
        |  /engine [agent|workflow]   quel Maître du jeu joue : la boucle d'agent ou le workflow (l'état est partagé)
        |  /lawyer [on|off]           l'arbitre des règles : vérifie chaque narration face aux changements d'état
        |  /language [en|fr]          la langue : les menus tout de suite, l'histoire à la prochaine aventure
        |  /quit                      quitter (aussi : quit, exit)
        """.trimMargin()

    override fun unknownCommand(command: String) = "Commande inconnue '$command'. Tapez /help."

    override fun newUsage(maxTheme: Int) = "Usage : /new <thème>, de 1 à $maxTheme caractères. Exemple : /new phare hanté"
    override fun forging(theme: String) = "Forge d'une aventure sur « $theme » : une suite fixe d'appels au LLM, suivez la trace..."
    override fun forgeInternalError(type: String, message: String?) = "Erreur interne dans la Forge : $type : $message"
    override val stillInCurrentAdventure = "Vous êtes toujours dans l'aventure en cours."
    override fun forgeFailed(step: String, reason: String) = "La Forge a échoué à l'étape '$step' : $reason"
    override val criticNeverPassed = "Le critique n'a jamais atteint la note de passage : la meilleure version est conservée."
    override fun saved(file: Path, name: String) = "Enregistrée : $file (/load $name)"
    override fun couldNotSave(type: String) = "Impossible d'enregistrer l'aventure ($type) ; on y joue quand même."

    override fun adventuresIn(dir: Path, names: List<String>) =
        "Aventures dans $dir : ${names.joinToString().ifEmpty { "aucune pour l'instant (/new <thème>)" }}"
    override fun builtIn(name: String, title: String) = "Intégrée : $name ($title). Usage : /load <nom>"
    override fun noAdventureNamed(name: String) = "Aucune aventure nommée '$name'. /load les liste."
    override val invalidAdventureName = "Nom invalide : utilisez un nom listé par /load (lettres minuscules, chiffres et tirets)."
    override fun cannotRead(name: String, reason: String) = "Impossible de lire '$name' : $reason"
    override fun notValidAdventure(name: String) = "'$name' n'est pas une aventure valide"
    override fun notPlayable(name: String) = "'$name' n'est pas jouable"
    override fun writtenIn(written: String, menus: String) =
        "Cette aventure a été écrite en $written : la narration sera en $menus, mais les noms de lieux, d'objets et de personnages restent tels quels."

    override val stateLabels = StateLabels(
        quest = "Quête :",
        location = "Lieu :",
        exits = "  Sorties :",
        items = "  Objets :",
        npcs = "  PNJ :",
        player = "Joueur :",
        inventory = "Inventaire :",
        flags = "Indicateurs :",
    )
    override fun stateTitle(title: String, turns: Int) = "$title - après le tour $turns"
    override val questStatusComplete = "ACCOMPLIE"
    override val questStatusFailed = "ÉCHOUÉE (personnage mort)"
    override val questStatusInProgress = "en cours"
    override val lockedExit = "[verrouillée]"
    override fun hp(hp: Int, maxHp: Int) = "PV $hp/$maxHp"
    override fun engineLine(engine: String, story: String, messages: Int) =
        "Moteur : $engine | histoire : $story | conversation du Maître du jeu agent : $messages messages"

    override val statsHeaders = listOf("composant", "appels", "entrée", "cache lu", "cache écrit", "sortie", "coût", "outils (err)", "abandons")
    override val statsSessionRow = "session"
    override fun unpriced(calls: Int) = " (+$calls sans prix)"
    override fun tokenBudget(used: String, limit: String, percent: String) = "Budget de tokens de la session : $used / $limit ($percent %)"
    override val pricingNote =
        "Estimation d'après dungeon.pricing dans application.yml. « entrée » est le total : il inclut cache lu et cache écrit."
    override fun traceFile(path: Path) = "Fichier de trace : $path"
    override fun routerSavings(saved: String, perTurn: String, routerCost: String) =
        " : environ $saved économisés, au coût moyen d'un tour de moteur ($perTurn), pour $routerCost d'appels au routeur"
    override fun routerSummary(inputs: Int, routes: String, avoided: Int, savings: String) =
        "Routeur : $inputs saisie(s), $routes. $avoided tour(s) de moteur évité(s)$savings."
    override fun lawyerSummary(checks: Int, mismatches: Int) = "Arbitre des règles : $checks vérification(s), $mismatches incohérence(s)."

    override fun traceLevel(level: String) = "Niveau de trace : $level"
    override val traceUsage = "Usage : /trace off|summary|full"
    override fun engineStatus(engine: String, available: List<String>) = "Moteur : $engine (disponibles : ${available.joinToString()})"
    override val engineUsage = "Usage : /engine agent|workflow"
    override fun engineSwitched(engine: String) =
        "Moteur : $engine. L'état du jeu est partagé ; chaque moteur garde sa propre mémoire des tours passés."
    override fun lawyerStatus(on: Boolean) =
        "Arbitre des règles : ${if (on) "activé (une incohérence est renvoyée une fois au moteur)" else "désactivé"}"
    override val lawyerUsage = "Usage : /lawyer on|off"

    override fun languageStatus(menus: String, story: String) = "Menus en $menus ; l'histoire en cours est en $story."
    override fun languageSwitched(menus: String) = "Menus en $menus."
    override fun storyStaysIn(story: String, menus: String) =
        "L'aventure en cours continue en $story. Pour jouer en $menus : /load sample, /new <thème> ou /load <nom>."
    override val languageUsage = "Usage : /language en|fr"
}
