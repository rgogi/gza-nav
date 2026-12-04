import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** Reads a `gza.*` server setting from gradle.properties (or -P on the command line). */
fun setting(name: String): String = "\"" + providers.gradleProperty("gza.$name").get() + "\""

android {
    namespace = "ge.gza.nav"
    compileSdk = 36

    defaultConfig {
        applicationId = "ge.gza.nav"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "OSRM_URL", setting("osrmUrl"))
        buildConfigField("String", "NOMINATIM_URL", setting("nominatimUrl"))
        buildConfigField("String", "TILE_URL", setting("tileUrl"))
        buildConfigField("String", "CONTACT_EMAIL", setting("contactEmail"))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Android for Cars App Library (templates, navigation manager) + Android Auto support.
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Only the JsonElement API is used, so the serialization compiler plugin is not needed.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
}
