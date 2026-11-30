package com.lylo.tablet

import android.app.Application
import com.lylo.tablet.robot.RobotAgent
import com.lylo.tablet.robot.RobotController

class LyloApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Sans effet sur une tablette sans services robot : les actions robot restent masquées.
        RobotController.connect(this)
        // IA intégrée du robot (AgentOS) pour l'accueil : micro coupé hors page d'accueil.
        RobotAgent.init(this)
    }
}
