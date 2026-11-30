package com.lylo.tablet.robot

import android.content.Context
import android.os.Build
import com.lylo.tablet.data.LocalPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Une seule app pour tablette classique et robot OrionStar.
 *
 * - [isOrionStarDevice] : matériel détecté (marque de l'appareil). Sert aux corrections
 *   d'affichage propres à l'écran du robot (densité 560 dpi, bandeau de la ROM) — elles ne
 *   dépendent PAS de l'interrupteur, sinon couper le mode robot rendrait l'écran inutilisable.
 * - [enabled] : interrupteur « Mode robot » de Configuration du robot (persisté). Active
 *   tous les comportements robot : connexion au SDK, déplacements, suivi du regard, audios,
 *   accompagnement vocal. Par défaut : activé sur un robot OrionStar, désactivé ailleurs.
 */
object RobotMode {
    val isOrionStarDevice: Boolean =
        Build.MANUFACTURER.equals("orionstar", ignoreCase = true) ||
            Build.BRAND.equals("orionstar", ignoreCase = true)

    private val _enabled = MutableStateFlow(isOrionStarDevice)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun init(context: Context) {
        _enabled.value = LocalPrefs(context).getString(LocalPrefs.KEY_ROBOT_MODE)
            ?.toBooleanStrictOrNull() ?: isOrionStarDevice
    }

    fun set(context: Context, value: Boolean) {
        LocalPrefs(context).putString(LocalPrefs.KEY_ROBOT_MODE, value.toString())
        _enabled.value = value
        RobotController.onRobotModeChanged(context, value)
    }
}
