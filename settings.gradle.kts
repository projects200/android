enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven {
            url = uri("https://devrepo.kakao.com/nexus/repository/kakaomap-releases/")
        }
    }
}


dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://devrepo.kakao.com/nexus/repository/kakaomap-releases/")
        }
        maven {
            url = uri("https://www.jitpack.io")
        }
    }
    versionCatalogs {
    }
}
rootProject.name = "undabang"
include(":app")
include(":domain")
include(":data")
include(":presentation")
include(":common")
include(":feature:auth")
include(":core:oauth")
include(":feature:profile")
include(":feature:exercise")
include(":feature:timer")
include(":feature:matching")
include(":feature:chatting")
include(":feature:feed")
