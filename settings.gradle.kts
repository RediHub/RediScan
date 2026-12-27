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

rootProject.name = "RediScan"

include(":app")
include(":feature:capture")
include(":feature:library")
include(":feature:export")
include(":core:imaging")
include(":core:storage")
include(":core:data")
include(":core:sync")
include(":sync:fake")
include(":sync:gdrive")
include(":sync:webdav")
include(":core:ocr")
include(":core:ui")
include(":feature:search")
