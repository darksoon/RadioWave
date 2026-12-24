pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "RadioWave"
include(":app")

// Core modules
include(":core:core-model")
include(":core:core-database")
include(":core:core-network")
include(":core:core-data")
include(":core:core-player")
include(":core:core-cast")
include(":core:core-ui")
// Podcasts: own database, RSS/OPML/iTunes and a separate playback service.
include(":core:core-podcast")
// Full backup of settings, favorites, podcasts, alarm …
include(":core:core-backup")

// Feature modules
include(":feature:feature-home")
include(":feature:feature-browse")
include(":feature:feature-favorites")
include(":feature:feature-player")
include(":feature:feature-settings")
// Saved tracks ("Gemerkte Titel"), shared by home and player.
include(":feature:feature-savedtracks")
// Programme reminders, shared by player, favorites and settings.
include(":feature:feature-reminders")
// Listening statistics page, opened from settings and home.
include(":feature:feature-stats")
include(":feature:feature-widget")
include(":feature:feature-podcasts")

// Android Auto
include(":auto")

// Emulator test client for the Android Auto browse tree (.github/workflows/auto-browse-test.yml).
// Only part of the build when requested with -Pradiowave.autotest=true, so regular builds,
// lint and releases stay unchanged.
if (providers.gradleProperty("radiowave.autotest").orNull == "true") {
    include(":autotest")
}
