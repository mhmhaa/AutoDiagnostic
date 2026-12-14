plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.example.autodiagnostic"

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.autodiagnostic"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val accountApi = providers.gradleProperty("accountApiUrl")
            .orElse("https://diagnostics.saykinwood.ru").get()
        require(accountApi.matches(Regex("[a-zA-Z0-9:/._-]*"))) { "Invalid accountApiUrl" }
        buildConfigField("String", "ACCOUNT_API_URL", "\"$accountApi\"")
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    androidResources {
        noCompress.add("tflite")
    }

    val localPilotDirectory = "ml/data/playback_audio_demo_v1"
    val localModelDirectory = "$localPilotDirectory/android"
    val modelDirectory = providers.gradleProperty("acousticModelDir").orElse(localModelDirectory)
    sourceSets.getByName("main").assets.directories.add(rootProject.file(modelDirectory.get()).absolutePath)
    sourceSets.getByName("main").assets.directories.add(rootProject.file("server/legal").absolutePath)
    val defaultParityDirectory = if (modelDirectory.get() == localModelDirectory) {
        "$localPilotDirectory/android_test_fixtures"
    } else {
        "ml/data/android_parity_inputs"
    }
    val parityDirectory = providers.gradleProperty("acousticParityDir").orElse(defaultParityDirectory)
    sourceSets.getByName("androidTest").assets.directories.add(rootProject.file(parityDirectory.get()).absolutePath)

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.lite.rt)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit)
}
