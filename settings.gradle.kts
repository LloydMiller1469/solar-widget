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
        // Google's Home APIs SDK, when present (it isn't published on a public Maven server).
        if (file("home-sdk").exists()) maven { url = uri(file("home-sdk")) }
        google()
        mavenCentral()
    }
}
rootProject.name = "SunsynkWidget"
include(":app")
include(":wear")
