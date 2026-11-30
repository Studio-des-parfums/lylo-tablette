package com.lylo.tablet.robot

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.ainirobot.agent.AgentCore
import com.ainirobot.agent.AppAgent
import com.ainirobot.agent.OnAgentStatusChangedListener
import com.ainirobot.agent.action.Action
import com.ainirobot.agent.action.ActionExecutor
import com.ainirobot.agent.action.Actions
import com.lylo.tablet.data.LocalPrefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "RobotAgent"
private const val ACTION_START = "com.lylo.tablet.START_PERFUME_CREATION"
private const val ACTION_GUIDE = "com.lylo.tablet.GUIDE_TO_PLACE"
private const val ACTION_WHERE_IS = "com.lylo.tablet.WHERE_IS_PLACE"
/** Silence du visiteur, après « Avez-vous besoin d'autre chose ? », avant le retour à sa place. */
private const val AFTER_ARRIVAL_SILENCE_MS = 5_000L
private const val ACTION_BACK_TO_PLACE = "com.lylo.tablet.BACK_TO_PLACE"

/**
 * Lieux vers lesquels l'IA du robot peut accompagner un visiteur depuis l'accueil.
 * [mapPoint] = nom EXACT du point sur la carte du robot (casse/accents ignorés).
 */
private enum class GuidePlace(
    /** Point de la carte ; null = pas de point, le robot indique seulement le chemin. */
    val mapPoint: String?,
    val description: String,
    val fr: String,
    val en: String,
    /** Indication de chemin, dite si le robot ne peut pas (ou ne doit pas) y aller. */
    val wayFr: String,
    val wayEn: String,
) {
    WC("wc", "les toilettes (WC)", "les toilettes", "the restrooms",
        "Les toilettes sont dans le couloir, à droite du bar.",
        "The restrooms are in the corridor, to the right of the bar."),
    ROOM_1("salle 1", "la salle de création 1, la grande salle", "la grande salle de création", "the large creation room",
        "La grande salle est la salle tout droit, en face du bar.",
        "The large room is straight ahead, opposite the bar."),
    ROOM_2("salle 2", "la salle de création 2, la petite salle", "la petite salle de création", "the small creation room",
        "La petite salle est la salle en face, à droite du bar.",
        "The small room is the one opposite, to the right of the bar."),
    VIP(null, "la salle VIP", "la salle VIP", "the VIP room",
        "La salle VIP est la salle juste à côté de l'accueil.",
        "The VIP room is right next to the reception."),
}

/**
 * Accueil par l'IA intégrée du robot (SDK AgentOS), alternative à l'accueil LiveKit + OpenAI
 * de [ReceptionController]. Le choix se fait dans Configuration du robot ([engine]).
 *
 * L'agent n'écoute et ne répond **que sur la page d'accueil** : partout ailleurs (quiz, session
 * vocale LiveKit, configuration…) son micro est coupé et sa planification désactivée, pour
 * laisser le micro à LiveKit. Les réponses viennent de la base « Knowledge Q&A » du portail
 * OrionStar (entreprise Europbots) et de la persona définie ici.
 *
 * appId : app/src/main/assets/actionRegistry.json (app « Lylo » du portail, Agent App Development).
 */
object RobotAgent {
    enum class Engine(val key: String) {
        /** Accueil historique : écoute locale puis session LiveKit `mode=reception` (OpenAI). */
        LIVEKIT("livekit"),
        /** IA intégrée du robot (AgentOS) : persona + base de connaissances du portail. */
        ROBOT_AI("robot_ai");

        companion object {
            fun from(key: String?) = entries.firstOrNull { it.key == key } ?: LIVEKIT
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var agent: AppAgent? = null
    private var onHome = false

    @Volatile var engine: Engine = Engine.LIVEKIT
        private set

    /** Action « Commencer » demandée à la voix (« oui, allons-y ») : navigation vers le parcours. */
    var onStartRequested: (() -> Unit)? = null

    val isRobotAi: Boolean get() = engine == Engine.ROBOT_AI

    fun init(app: Application) {
        engine = Engine.from(LocalPrefs(app).getString(LocalPrefs.KEY_RECEPTION_ENGINE))
        // Sur une tablette classique, pas de service AgentOS : on ne crée rien.
        if (!RobotMode.isOrionStarDevice) return
        runCatching {
            agent = object : AppAgent(app) {
                override fun onCreate() {
                    setPersona(
                        "Tu t'appelles Rose, l'hôtesse d'accueil du Studio des Parfums (21 rue des Écouffes, " +
                            "Paris 4e), chaleureuse, élégante et concise. Tu accueilles les visiteurs et leur " +
                            "présentes Lylo, l'application de création de parfum sur mesure. Tu réponds dans " +
                            "la langue du visiteur (français ou anglais)."
                    )
                    setStyle("Phrases courtes et naturelles, à l'oral, vouvoiement, une question à la fois.")
                    setObjective(
                        "Répondre aux questions des visiteurs sur le Studio des Parfums. Quand on demande où se " +
                            "trouve un lieu (toilettes, salle de création, salle VIP), indiquer le chemin puis " +
                            "proposer d'accompagner, et n'accompagner qu'avec l'accord du visiteur ; pour la salle " +
                            "de création, demander « la grande ou la petite salle ? » si ce n'est pas précisé. " +
                            "Donner envie de " +
                            "créer son parfum sur mesure. Quand la personne veut commencer, déclencher " +
                            "l'action de démarrage de la création de parfum."
                    )
                    registerAction(Actions.SAY)
                    registerAction(Actions.KNOWLEDGE_QA)
                    registerAction(startAction())
                    registerAction(whereIsAction())
                    registerAction(guideAction())
                    registerAction(backToPlaceAction())
                    setOnAgentStatusChangedListener(object : OnAgentStatusChangedListener {
                        override fun onStatusChanged(status: String, message: String?): Boolean {
                            Log.d(TAG, "Agent status=$status message=$message")
                            onAgentStatus(status)
                            return false
                        }
                    })
                }

                override fun onExecuteAction(action: Action, params: Bundle?): Boolean = false
            }
            Log.d(TAG, "AppAgent créé (engine=$engine)")
        }.onFailure { Log.w(TAG, "AgentOS indisponible, accueil IA robot désactivé", it) }
        apply()
    }

    fun setEngine(context: Context, value: Engine) {
        engine = value
        LocalPrefs(context).putString(LocalPrefs.KEY_RECEPTION_ENGINE, value.key)
        if (value == Engine.ROBOT_AI) ReceptionController.stop("engine_robot_ai")
        apply()
    }

    /** L'IA du robot écoute et parle (page d'accueil, mode réception IA du robot). */
    val isActive: Boolean
        get() = agent != null && onHome && engine == Engine.ROBOT_AI &&
            ReceptionController.enabled && RobotMode.enabled.value

    /**
     * Phrase d'accroche dite par l'IA du robot elle-même (même voix que la conversation) quand
     * une personne entre dans son champ de vision. Appelé par [GreetingPlayer].
     */
    fun greet() {
        if (!isActive) return
        val en = guideLanguage() == "en"
        say(if (en) "Hello! Do you need any information?" else "Bonjour ! Avez-vous besoin d'informations ?")
    }

    /** Page d'accueil visible ou non (HomeScreen). */
    fun setOnHome(visible: Boolean) {
        onHome = visible
        apply()
    }

    /** Avant d'ouvrir la session LiveKit du quiz : micro libéré quoi qu'il arrive. */
    fun releaseForSession() {
        onHome = false
        apply()
    }

    /** À appeler quand l'interrupteur « Mode réception » change. */
    fun refresh() = apply()

    private fun apply() {
        val a = agent ?: return
        val active = onHome && engine == Engine.ROBOT_AI && ReceptionController.enabled && RobotMode.enabled.value
        runCatching {
            if (!active) {
                AgentCore.stopTTS()
                AgentCore.clearContext()
            }
            a.isMicrophoneMuted = !active
            a.isDisablePlan = !active
            a.isEnableVoiceBar = active
            AgentCore.isMicrophoneMuted = !active
            AgentCore.isDisablePlan = !active
        }.onFailure { Log.w(TAG, "Bascule micro/IA impossible", it) }
        Log.d(TAG, "Accueil IA robot actif=$active (home=$onHome engine=$engine)")
    }

    /** Langue des phrases d'accompagnement ("fr" / "en"), celle choisie sur l'accueil. */
    private fun guideLanguage(): String = if (GreetingPlayer.language == "en") "en" else "fr"

    private fun say(text: String, onEnd: (() -> Unit)? = null) {
        val callback = onEnd?.let { done ->
            object : com.ainirobot.agent.TTSCallback {
                override fun onTaskEnd(status: Int, result: String?) { main.post(done) }
            }
        }
        runCatching { AgentCore.tts(text, 180_000L, callback) }
            .onFailure { Log.w(TAG, "TTS impossible", it); onEnd?.let { main.post(it) } }
    }

    // ── Après l'arrivée : « Avez-vous besoin d'autre chose ? » ─────────────────────────────
    /** Le robot est arrivé et attend la réponse du visiteur avant de rentrer. */
    @Volatile private var awaitingAfterArrival = false
    private val backToPlaceRunnable = Runnable { goBackToPlace(silent = true) }

    private fun startSilenceTimer() {
        main.removeCallbacks(backToPlaceRunnable)
        if (awaitingAfterArrival) main.postDelayed(backToPlaceRunnable, AFTER_ARRIVAL_SILENCE_MS)
    }

    private fun cancelSilenceTimer() = main.removeCallbacks(backToPlaceRunnable)

    /** Dernière activité de conversation (le visiteur parle / l'IA répond). */
    @Volatile private var lastConversationAt = 0L

    /** Conversation en cours ou récente (< 10 s) : l'accroche ne doit pas la couper. */
    fun isInConversation(): Boolean =
        awaitingAfterArrival ||
            android.os.SystemClock.elapsedRealtime() - lastConversationAt < 10_000L

    /** Statuts de l'agent pendant l'attente : le visiteur parle → on attend ; réponse finie → 5 s. */
    private fun onAgentStatus(status: String) {
        if (status == "listening" || status == "processing" || status == "thinking" || status == "reset_status") {
            lastConversationAt = android.os.SystemClock.elapsedRealtime()
        }
        if (!awaitingAfterArrival) return
        when (status) {
            "listening", "processing", "thinking" -> main.post { cancelSilenceTimer() }
            "reset_status" -> main.post { startSilenceTimer() }
        }
    }

    /** Retour à la station : sans réponse ([silent]) ou parce que le visiteur n'a besoin de rien. */
    private fun goBackToPlace(silent: Boolean) {
        if (!awaitingAfterArrival) return
        awaitingAfterArrival = false
        cancelSilenceTimer()
        val en = guideLanguage() == "en"
        val text = when {
            silent && en -> "I'm going back to my place."
            silent -> "Je retourne à ma place."
            en -> "Very well, have a nice day! I'm going back to my place."
            else -> "Très bien, bonne journée ! Je retourne à ma place."
        }
        say(text) { RobotController.returnToCharge() }
    }

    /** « Non merci, c'est tout » après un accompagnement → retour à sa place. */
    private fun backToPlaceAction() = Action(
        ACTION_BACK_TO_PLACE,
        "Retourner à sa place",
        "Juste après avoir accompagné un visiteur, quand il répond qu'il n'a besoin de rien d'autre " +
            "(« non merci », « c'est tout », « ça ira »), déclenche cette action pour retourner à ta place.",
        emptyList(),
        object : ActionExecutor {
            override fun onExecute(action: Action, params: Bundle?): Boolean {
                Log.d(TAG, "Action Retourner à sa place (attente=$awaitingAfterArrival)")
                action.notify()
                main.post { goBackToPlace(silent = false) }
                return true
            }
        },
    )

    /**
     * « Où sont les toilettes ? » → le robot annonce qu'il accompagne, se déplace vers le point
     * de la carte, annonce l'arrivée, puis retourne seul à sa station après [GUIDE_RETURN_DELAY_MS].
     */
    private val placesDoc: String
        get() = GuidePlace.entries.joinToString("; ") { "${it.name} = ${it.description}" }

    private fun placeParam(required: Boolean) = com.ainirobot.agent.base.Parameter(
        "place",
        com.ainirobot.agent.base.ParameterType.ENUM,
        "Lieu concerné",
        required,
        GuidePlace.entries.map { it.name },
    )

    /** Dernier lieu indiqué : un simple « oui » à « souhaitez-vous que je vous y emmène ? » y mène. */
    @Volatile private var lastIndicatedPlace: GuidePlace? = null

    /** « Où sont les toilettes ? » → indication du chemin + proposition d'accompagner, sans bouger. */
    private fun whereIsAction() = Action(
        ACTION_WHERE_IS,
        "Indiquer",
        "Quand le visiteur demande OÙ se trouve un lieu du Studio (par exemple « où sont les " +
            "toilettes ? »), indique le chemin et propose de l'accompagner, sans te déplacer. " +
            "Lieux : $placesDoc. Si le visiteur dit seulement « la salle de création », demande d'abord " +
            "« La grande salle ou la petite salle ? » avant de déclencher cette action.",
        listOf(placeParam(required = true)),
        object : ActionExecutor {
            override fun onExecute(action: Action, params: Bundle?): Boolean {
                val place = GuidePlace.entries.firstOrNull { it.name == params?.getString("place") }
                Log.d(TAG, "Action Indiquer place=$place")
                action.notify()
                if (place != null) main.post { indicate(place) }
                return true
            }
        },
    )

    /** Accompagnement physique : seulement après accord du visiteur ou demande explicite. */
    private fun guideAction() = Action(
        ACTION_GUIDE,
        "Accompagner",
        "Accompagne physiquement le visiteur jusqu'à un lieu du Studio, UNIQUEMENT s'il accepte " +
            "d'être accompagné (par exemple « oui » après « souhaitez-vous que je vous y emmène ? ») ou " +
            "s'il demande explicitement à être emmené (« emmenez-moi aux toilettes »). Ne pas utiliser " +
            "pour une simple question « où est… ? » (utiliser l'action Indiquer). Lieux : $placesDoc. " +
            "Si le lieu n'est pas précisé, c'est le dernier lieu indiqué.",
        listOf(placeParam(required = false)),
        object : ActionExecutor {
            override fun onExecute(action: Action, params: Bundle?): Boolean {
                val place = GuidePlace.entries.firstOrNull { it.name == params?.getString("place") }
                    ?: lastIndicatedPlace
                Log.d(TAG, "Action Accompagner place=$place")
                action.notify()
                if (place != null) main.post { startGuide(place) }
                return true
            }
        },
    )

    private fun indicate(place: GuidePlace) {
        val en = guideLanguage() == "en"
        val canGuide = place.mapPoint != null && RobotController.available.value
        lastIndicatedPlace = place.takeIf { canGuide }
        val way = if (en) place.wayEn else place.wayFr
        say(
            when {
                !canGuide -> way
                en -> "$way Would you like me to take you there?"
                else -> "$way Souhaitez-vous que je vous y emmène ?"
            }
        )
    }

    private var guideJob: kotlinx.coroutines.Job? = null

    private fun startGuide(place: GuidePlace) {
        val en = guideLanguage() == "en"
        val point = place.mapPoint
        if (point == null || !RobotController.available.value ||
            RobotController.navigation.value is RobotController.NavigationState.Moving
        ) {
            // Pas de point sur la carte, robot indisponible ou déjà en route : on indique le chemin.
            say(if (en) place.wayEn else place.wayFr)
            return
        }
        // Nouvelle destination demandée pendant l'attente après une arrivée : on y va directement.
        awaitingAfterArrival = false
        cancelSilenceTimer()
        say(if (en) "Follow me, I'll take you to ${place.en}." else "Suivez-moi, je vous accompagne vers ${place.fr}.")
        RobotController.navigateTo(point)
        guideJob?.cancel()
        guideJob = kotlinx.coroutines.MainScope().launch {
            val result = RobotController.navigation.first {
                it is RobotController.NavigationState.Arrived || it is RobotController.NavigationState.Failed
            }
            RobotController.clearNavigationResult()
            if (result is RobotController.NavigationState.Arrived) {
                awaitingAfterArrival = true
                say(if (en) "Here we are: ${place.en}. Do you need anything else?" else "Nous y voilà : ${place.fr}. Avez-vous besoin d'autre chose ?") {
                    startSilenceTimer()
                }
            } else {
                Log.w(TAG, "Accompagnement impossible : $result")
                // Le robot a pu s'arrêter en route : il rentre à sa place.
                RobotController.returnToCharge()
                say(if (en) "Sorry, I can't take you there right now. ${place.wayEn}" else "Désolée, je ne peux pas vous y emmener pour le moment. ${place.wayFr}")
            }
        }
    }

    private fun startAction() = Action(
        ACTION_START,
        "Commencer",
        "Lance la création de parfum personnalisé, quand le visiteur accepte ou demande à commencer " +
            "(par exemple « oui », « allons-y », « je veux créer mon parfum »).",
        emptyList(),
        object : ActionExecutor {
            override fun onExecute(action: Action, params: Bundle?): Boolean {
                Log.d(TAG, "Action Commencer déclenchée à la voix")
                // Le visiteur lance le parcours sur place : le robot ne repart pas avec l'écran.
                awaitingAfterArrival = false
                main.post { cancelSilenceTimer() }
                main.post { onStartRequested?.invoke() }
                action.notify()
                return true
            }
        },
    )
}
