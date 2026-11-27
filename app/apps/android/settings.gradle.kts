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
rootProject.name = "CognitiveFirewall"
include(":app")
// Debug-only emulator testbed (synthetic feed). Never a dependency of :app, never shipped.
include(":testbed")
