pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        // SDK AgentOS d'OrionStar (IA intégrée du robot). Identifiants publics fournis par la doc
        // officielle : https://github.com/orionagent/agentos-sdk
        maven {
            url = uri("https://npm.ainirobot.com/repository/maven-public/")
            credentials {
                username = "agentMaven"
                password = "agentMaven"
            }
        }
    }
}

rootProject.name = "Lylo Tablet"
include(":app")
