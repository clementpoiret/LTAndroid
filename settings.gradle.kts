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

rootProject.name = "LTAndroid"

include(
    ":policy-engine",
    ":session-core",
    ":lt-transport",
    ":storage-local",
    ":editor-bridge",
    ":app",
    ":test-harness",
)
