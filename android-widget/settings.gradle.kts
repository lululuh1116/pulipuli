// PuliPuli 小工具（LULU 2026-12-13 Q38B、Q40A）：恩恩手機桌面的預約小工具。做法照 ALAYA 小工具（personal-lulu-todo-mcp 的 android-widget）。
// 只用 Kotlin 標準函式庫與 Android 本身的功能，沒有第三方套件（測試用的 JUnit 只在打包前的測試用，不進 App）。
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
rootProject.name = "pulipuli-widget"
include(":app")
