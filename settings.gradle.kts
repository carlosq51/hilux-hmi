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

rootProject.name = "HiluxHMI"
include(":app")     // radio (launcher)
include(":phone")   // celular: Hilux Link
include(":hmi")     // interfaz del radio, compartida (radio + vista previa en el celular)
include(":updater") // actualizaciones desde GitHub Releases (lo usan ambas apps)
