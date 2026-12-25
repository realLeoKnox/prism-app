import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// FCM: only apply google-services when a real google-services.json is present.
// Without it the app still builds/runs; Firebase init is a no-op and token
// fetch fails gracefully (see README). Drop the real file into app/ to enable.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}
android {
    namespace = "app.prism.mail"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.prism.mail"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "0.2.0"
        // Default server injected at build time: set prismServer in
        // local.properties or pass -PprismServer=https://your-server.example
        val prismServer = System.getenv("PRISM_SERVER")?.takeIf { it.isNotBlank() }
            ?: (project.findProperty("prismServer") as String?)
            ?: Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }.getProperty("prismServer")
            ?: ""
        buildConfigField("String", "DEFAULT_SERVER", "\"$prismServer\"")
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}
dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.firebase:firebase-messaging:24.0.0")
}
