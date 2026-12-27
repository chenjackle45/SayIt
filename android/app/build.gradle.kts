import java.util.Properties


plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "tw.jackle.sayit"
    compileSdk = 36

    defaultConfig {
        applicationId = "tw.jackle.sayit"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 上架用的上傳金鑰放在 repo 外（預設 ~/.android-keys/sayit-upload.properties，可用
    // -PsayitUploadKeyProperties=<路徑> 改）；沒有這個檔時 release 照舊不簽章，CI 不受影響。
    val uploadKeyFile = file(
        (findProperty("sayitUploadKeyProperties") as String?)
            ?: "${System.getProperty("user.home")}/.android-keys/sayit-upload.properties"
    )
    val uploadKey = if (uploadKeyFile.exists()) {
        Properties().apply { uploadKeyFile.inputStream().use { load(it) } }
    } else {
        null
    }
    signingConfigs {
        if (uploadKey != null) {
            create("upload") {
                storeFile = file(uploadKey.getProperty("storeFile"))
                storePassword = uploadKey.getProperty("storePassword")
                keyAlias = uploadKey.getProperty("keyAlias")
                keyPassword = uploadKey.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (uploadKey != null) signingConfig = signingConfigs.getByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 測試卡住時，紀錄最後一行就是正在跑的那一條。
        unitTests.all { it.testLogging { events("started") } }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// 繁簡字表不進 git（.gitignore 排除），漏跑生成腳本會組出缺檔的安裝檔、繁中轉換整段失效，所以建置前先擋下
val checkOpenCcAssets by tasks.registering {
    val assetDir = layout.projectDirectory.dir("src/main/assets/opencc")
    doLast {
        val missing = listOf("cn2tw.bin", "LICENSE.opencc-js", "THIRD_PARTY_LICENSES.md")
            .filterNot { assetDir.file(it).asFile.isFile }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "缺少繁簡字表資源 ${missing.joinToString()}。請先在 repo 根目錄執行：node scripts/prepare-android-opencc.mjs",
            )
        }
    }
}
tasks.named("preBuild") { dependsOn(checkOpenCcAssets) }
