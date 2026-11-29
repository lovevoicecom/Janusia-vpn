plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Read the shared settings from docs/config.js so you edit ONE file only.
val cfgText = rootProject.file("../docs/config.js").readText()
fun cfg(key: String): String =
    Regex(key + "\\s*:\\s*\"([^\"]*)\"").find(cfgText)?.groupValues?.get(1) ?: ""

android {
    namespace = "com.janusia.vpn"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.janusia.vpn"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "SUPABASE_URL", "\"${cfg("SUPABASE_URL")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${cfg("SUPABASE_ANON_KEY")}\"")
        buildConfigField("String", "API_URL", "\"${cfg("API_URL")}\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.wireguard.android:tunnel:1.0.20230706")
}
