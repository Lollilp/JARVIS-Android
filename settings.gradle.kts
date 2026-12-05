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
    }
}
rootProject.name = "GPTWake"
include(":app")
if (providers.gradleProperty("voiceCoreLab").orNull == "true") {
    include(":voice-core-lab")
}
if (providers.gradleProperty("cloudCoreLab").orNull == "true") {
    include(":cloud-core-lab")
}
