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
        // GitHub Actions 빌드 번호를 버전 번호로 써서, 새 빌드가 항상 이전 것 위에 업데이트되게 함
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = run
        versionName = "1.0.$run"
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
