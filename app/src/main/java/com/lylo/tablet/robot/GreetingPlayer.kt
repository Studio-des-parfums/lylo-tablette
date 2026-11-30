package com.lylo.tablet.robot

import android.content.Context
import android.os.SystemClock
import com.lylo.tablet.data.LocalPrefs

/**
 * Personne perdue puis retrouvée en moins de ce délai : c'est la même personne (le suivi du
 * regard décroche facilement), on ne relance pas l'accroche.
 */
private const val SAME_PERSON_GRACE_MS = 10_000L

/** Délai par défaut entre deux messages (évite la boucle quand il y a du monde). */
private const val DEFAULT_COOLDOWN_S = 60

/**
 * Message d'accueil vocal quand le robot détecte quelqu'un (voir RobotController, suivi du
 * regard), dans la langue de l'interface. Actif seulement quand [enabled] (page d'accueil) et
 * que le réglage de Configuration du robot l'autorise. Lecture via [VoicePlayer].
 */
object GreetingPlayer {
    @Volatile var enabled = false
    @Volatile var language: String = "fr"

    /** Réglage de la page Configuration du robot (persisté) : coupe le message d'accueil. */
    @Volatile var soundEnabled = true
        private set

    /**
     * Délai minimum (s) entre deux messages ; 0 = à chaque détection (jamais deux messages
     * en même temps : une détection pendant la lecture est ignorée).
     */
    @Volatile var cooldownSeconds = DEFAULT_COOLDOWN_S
        private set

    /** Choix proposés dans Configuration du robot. */
    val COOLDOWN_CHOICES = listOf(0, 30, 60, 120, 300)

    private var lastPlayedAt = 0L
    @Volatile private var lastLostAt = 0L

    /** Appelé quand le suivi du regard perd la personne qu'il suivait. */
    fun onPersonLost() {
        lastLostAt = SystemClock.elapsedRealtime()
    }

    fun init(context: Context) {
        VoicePlayer.init(context)
        ReceptionController.init(context)
        val prefs = LocalPrefs(context)
        soundEnabled = prefs.getString(LocalPrefs.KEY_GREETING_ENABLED) != "false"
        cooldownSeconds = prefs.getString(LocalPrefs.KEY_GREETING_COOLDOWN_S)?.toIntOrNull() ?: DEFAULT_COOLDOWN_S
    }

    fun setSoundEnabled(context: Context, value: Boolean) {
        soundEnabled = value
        LocalPrefs(context).putString(LocalPrefs.KEY_GREETING_ENABLED, value.toString())
        if (!value) stop()
    }

    fun setCooldownSeconds(context: Context, value: Int) {
        cooldownSeconds = value
        LocalPrefs(context).putString(LocalPrefs.KEY_GREETING_COOLDOWN_S, value.toString())
    }

    @Synchronized
    fun onPersonDetected() {
        if (!enabled || VoicePlayer.isPlaying) return
        // Pas d'accroche tant que le robot n'est pas revenu à sa place (accompagnement en cours).
        if (RobotController.awayFromBase) return
        if (RobotAgent.isRobotAi) {
            // Accueil IA du robot : c'est l'IA elle-même qui parle (même voix), plus d'audio enregistré.
            if (!soundEnabled || !RobotAgent.isActive) return
            val now = SystemClock.elapsedRealtime()
            // Même personne retrouvée après une perte de suivi, ou conversation en cours : pas d'accroche.
            if (lastLostAt != 0L && now - lastLostAt < SAME_PERSON_GRACE_MS) return
            if (RobotAgent.isInConversation()) return
            if (lastPlayedAt != 0L && now - lastPlayedAt < cooldownSeconds * 1_000L) return
            lastPlayedAt = now
            RobotAgent.greet()
            return
        }
        // Accueil LiveKit : après le message, on ouvre l'écoute. Accueil IA du robot : le robot
        // écoute de lui-même (AgentOS), le message audio sert seulement d'accroche.
        val reception = ReceptionController.enabled && !RobotAgent.isRobotAi
        if (!soundEnabled && !reception) return
        val now = SystemClock.elapsedRealtime()
        if (lastPlayedAt != 0L && now - lastPlayedAt < cooldownSeconds * 1_000L) return
        if (reception && !ReceptionController.canEngage()) return
        if (!soundEnabled) {
            // Mode réception sans message audio : on écoute directement.
            if (reception) { lastPlayedAt = now; ReceptionController.onPersonEngaged(language) }
            return
        }
        val onDone: (() -> Unit)? = if (reception) {
            { ReceptionController.onPersonEngaged(language) }
        } else null
        if (VoicePlayer.play(VoicePlayer.Cue.GREETING, language, onDone)) lastPlayedAt = now
    }

    fun stop() = VoicePlayer.stop()
}
