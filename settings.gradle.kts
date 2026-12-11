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
        // LiquidDock（自发布，含 Kyant Backdrop/Shapes）
        mavenLocal()
    }
}

rootProject.name = "CourseTable"
include(":app")
include(":core")
