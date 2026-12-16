pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "UCRT"
// app: Android 6.0 以上。legacy: Android 4.0〜5.1(画面は View。共通の処理は core/ のソースをどちらにも入れる)
include(":app")
include(":legacy")
// Fiesta Home: simple car launcher with a built-in USB CD player (Sam Fox)
include(":fiesta")
include(":fiestaprobe")
// Fiesta CD: the Fiesta's own USB CD player (forked from MG CD; owns the drive, never hangs the screen)
include(":fiestacd")
include(":fiestahelper")
