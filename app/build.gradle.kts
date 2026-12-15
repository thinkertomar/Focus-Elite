import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.focusguardpro.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.focuselite.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 9
        versionName = "1.5.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("debugConfig") {
            val rootKeystore = file("${rootDir}/debug.keystore")
            val base64Keystore = file("${rootDir}/debug.keystore.base64")
            val backupKeystore = file("${rootDir}/gradle/focus-elite-signing.b64")
            if (!rootKeystore.exists() || rootKeystore.length() == 0L) {
                val source = when {
                    base64Keystore.exists() && base64Keystore.length() > 0 -> base64Keystore
                    backupKeystore.exists() && backupKeystore.length() > 0 -> backupKeystore
                    else -> null
                }
                if (source != null) {
                    try {
                        val decoded = Base64.getMimeDecoder().decode(source.readText().trim())
                        rootKeystore.writeBytes(decoded)
                    } catch (_: Exception) {}
                }
            }
            if (rootKeystore.exists() && rootKeystore.length() > 0) {
                storeFile = rootKeystore
            }
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debugConfig")
        }
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        dataBinding = true
        buildConfig = true
    }

    androidResources {
        noCompress += "pak"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(files("libs/app-classes.jar"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("androidx.health.connect:connect-client:1.1.0-alpha10")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
}
