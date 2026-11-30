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
/** Pause sur place avant le retour du robot à sa station. */
private const val GUIDE_RETURN_DELAY_MS = 8_000L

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
                        "Répondre aux questions des visiteurs sur le Studio des Parfums, les accompagner aux " +
                            "toilettes, dans une salle de création ou à la salle VIP s'ils le demandent (en demandant « la grande ou " +
                            "la petite salle ? » s'ils ne précisent pas), et donner envie de " +
                            "créer son parfum sur mesure. Quand la personne veut commencer, déclencher " +
                            "l'action de démarrage de la création de parfum."
                    )
                    registerAction(Actions.SAY)
                    registerAction(Actions.KNOWLEDGE_QA)
                    registerAction(startAction())
                    registerAction(guideAction())
                    setOnAgentStatusChangedListener(object : OnAgentStatusChangedListener {
                        override fun onStatusChanged(status: String, message: String?): Boolean {
                            Log.d(TAG, "Agent status=$status message=$message")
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

    private fun say(text: String) {
        runCatching { AgentCore.tts(text, 180_000L, null) }
            .onFailure { Log.w(TAG, "TTS impossible", it) }
    }

    /**
     * « Où sont les toilettes ? » → le robot annonce qu'il accompagne, se déplace vers le point
     * de la carte, annonce l'arrivée, puis retourne seul à sa station après [GUIDE_RETURN_DELAY_MS].
     */
    private fun guideAction() = Action(
        ACTION_GUIDE,
        "Accompagner",
        "Accompagne physiquement le visiteur jusqu'à un lieu du Studio quand il demande où il se trouve " +
            "ou demande à y aller (par exemple « où sont les toilettes ? »). Lieux : " +
            GuidePlace.entries.joinToString("; ") { "${it.name} = ${it.description}" } + ". " +
            "IMPORTANT : si le visiteur demande seulement « la salle de création » sans préciser " +
            "laquelle, ne déclenche PAS cette action : demande-lui d'abord « La grande salle ou la " +
            "petite salle ? », puis déclenche l'action avec ROOM_1 (grande) ou ROOM_2 (petite).",
        listOf(
            com.ainirobot.agent.base.Parameter(
                "place",
                com.ainirobot.agent.base.ParameterType.ENUM,
                "Lieu demandé par le visiteur",
                true,
                GuidePlace.entries.map { it.name },
            )
        ),
        object : ActionExecutor {
            override fun onExecute(action: Action, params: Bundle?): Boolean {
                val place = GuidePlace.entries.firstOrNull { it.name == params?.getString("place") }
                Log.d(TAG, "Action Accompagner place=$place")
                action.notify()
                if (place == null) return true
                main.post { startGuide(place) }
                return true
            }
        },
    )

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
        say(if (en) "Follow me, I'll take you to ${place.en}." else "Suivez-moi, je vous accompagne vers ${place.fr}.")
        RobotController.navigateTo(point)
        guideJob?.cancel()
        guideJob = kotlinx.coroutines.MainScope().launch {
            val result = RobotController.navigation.first {
                it is RobotController.NavigationState.Arrived || it is RobotController.NavigationState.Failed
            }
            RobotController.clearNavigationResult()
            if (result is RobotController.NavigationState.Arrived) {
                say(if (en) "Here we are: ${place.en}. I'm heading back to the entrance." else "Nous y voilà : ${place.fr}. Je retourne à l'accueil.")
                kotlinx.coroutines.delay(GUIDE_RETURN_DELAY_MS)
                RobotController.returnToCharge()
            } else {
                Log.w(TAG, "Accompagnement impossible : $result")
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
                main.post { onStartRequested?.invoke() }
                action.notify()
                return true
            }
        },
    )
}
