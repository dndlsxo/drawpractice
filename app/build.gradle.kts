plugins {
    id("com.android.application")
}

android {
    namespace = "com.drawpractice.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.drawpractice.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 서명 키는 저장소에 넣지 않고 GitHub Secrets(DRAWPRACTICE_KEYSTORE_BASE64)로 받습니다.
    // 같은 키로 서명해야 새 버전이 기존 앱 위에 덮어 설치됩니다.
    // 키가 없으면(시험 빌드) 디버그 키로 서명합니다.
    val keystorePath = System.getenv("DP_KEYSTORE_PATH")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("DP_KEYSTORE_PASSWORD") ?: "drawpractice-key"
                keyAlias = System.getenv("DP_KEY_ALIAS") ?: "drawpractice"
                keyPassword = System.getenv("DP_KEY_PASSWORD") ?: "drawpractice-key"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystorePath != null) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
}
