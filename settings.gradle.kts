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
        maven { url = uri("https://api.xposed.info/") }
    }
}

rootProject.name = "PrismKit"

include(":app")
include(":core:model")
include(":core:ui")
include(":core:privilege")
include(":core:backend")
include(":core:ota-proto")
include(":hook-xposed")
include(":feature:home")
include(":feature:integrity")
include(":feature:spoof")
include(":feature:payload")
include(":feature:overlay")
include(":feature:settings")
