plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** Address of the cloud as given in gradle.properties or on the command line, or [default]. */
fun rainmakerUrl(name: String, default: String): String =
    (project.findProperty("rainmaker.$name") as String?)?.trim()?.trimEnd('/')?.ifEmpty { null } ?: default

android {
    namespace = "com.esp32remote.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.esp32remote.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        // The public ESP RainMaker cloud. Point these at another deployment with
        // -Prainmaker.baseUrl=https://... -Prainmaker.claimBaseUrl=https://...
        buildConfigField("String", "RAINMAKER_BASE_URL", "\"${rainmakerUrl("baseUrl", "https://api.rainmaker.espressif.com")}\"")
        buildConfigField("String", "RAINMAKER_CLAIM_BASE_URL", "\"${rainmakerUrl("claimBaseUrl", "https://esp-claiming.rainmaker.espressif.com")}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // The classes under test log through android.util.Log.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    implementation(libs.esp.idf.provisioning)
    implementation(libs.eventbus)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)

    testImplementation(libs.junit)
}
