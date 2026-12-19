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
        // esp-idf-provisioning-android (the BLE provisioning library of the official
        // RainMaker app) is only published on JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "EspRemote"
include(":app")
