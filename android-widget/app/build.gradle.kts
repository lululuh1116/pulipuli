plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 每次打包的版本號跟著 GitHub 流程的執行次數遞增，手機才會當成「更新」直接裝上去。
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "tw.lulu.pulipuli.widget"
    compileSdk = 35

    defaultConfig {
        applicationId = "tw.lulu.pulipuli.widget"
        minSdk = 26
        // 目標版本 34：跟 ALAYA 小工具一樣，不讓 Android 15 強制畫面延伸到狀態列底下；自己安裝的 App 不受 Google Play 目標版本規定限制。
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // 只給這個自用 App 簽章的除錯簽章（不是任何服務的密碼或金鑰）。密碼用 Android 除錯簽章慣例的 "android"。
    // 每次打包都用同一把，更新時不用先刪掉 App。
    signingConfigs {
        create("pulipuli") {
            storeFile = file("pulipuli-widget-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("pulipuli")
        }
        debug {
            signingConfig = signingConfigs.getByName("pulipuli")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.all { test ->
            // CI 或本機可以用 -PpayloadOut=檔名 把新增預約的內容寫出來，給網頁版的白名單驗證比對（tests/widget-payload.test.js）
            project.findProperty("payloadOut")?.let { test.systemProperty("payloadOut", it.toString()) }
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 電腦上跑測試時用真的 org.json（Android 的只有空殼）；不進 App
    testImplementation("org.json:json:20240303")
}
