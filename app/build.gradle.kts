plugins {
    // AGP 9 부터는 Kotlin 지원이 내장되어 있어 kotlin-android 플러그인을 따로 넣지 않습니다.
    id("com.android.application")
}

android {
    namespace = "io.github.nabilera1.spenoverlay"
    compileSdk = 36

    defaultConfig {
        // Google Play 에 한 번 올리면 applicationId 는 영원히 바꿀 수 없습니다.
        applicationId = "io.github.nabilera1.spenoverlay"
        minSdk = 26          // Android 8.0 이상 (TYPE_APPLICATION_OVERLAY 필요)
        targetSdk = 36       // Android 16 – 2026년 8월 31일부터 Play 필수
        versionCode = 2
        versionName = "0.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// 외부 라이브러리 없이 안드로이드 기본 기능만 사용합니다 (오류 가능성 최소화).
