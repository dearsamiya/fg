plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.csm.ai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.csm.ai"
        minSdk = 26
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.0.$runNumber"
        buildConfigField("String", "CSM_AI_REGISTRY_URL", "\"${System.getenv("CSM_AI_REGISTRY_URL") ?: ""}\"")
        buildConfigField("String", "CAT_WORKER_URL", "\"${System.getenv("CAT_WORKER_URL") ?: ""}\"")
        buildConfigField("String", "CAT_WORKER_BACKUP_URL", "\"${System.getenv("CAT_WORKER_BACKUP_URL") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V3", "\"${System.getenv("CSM_AI_URL_V3") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V4", "\"${System.getenv("CSM_AI_URL_V4") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V5", "\"${System.getenv("CSM_AI_URL_V5") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V6", "\"${System.getenv("CSM_AI_URL_V6") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V7", "\"${System.getenv("CSM_AI_URL_V7") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V8", "\"${System.getenv("CSM_AI_URL_V8") ?: ""}\"")
        buildConfigField("String", "CSM_AI_URL_V9", "\"${System.getenv("CSM_AI_URL_V9") ?: ""}\"")
    }

    val ksPath = System.getenv("KEYSTORE_PATH")
    signingConfigs {
        if (ksPath != null && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfigs.findByName("release")?.let { signingConfig = it }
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
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")

}
