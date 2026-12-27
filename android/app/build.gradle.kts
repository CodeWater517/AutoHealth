plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.autohealth.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        applicationId = "dev.autohealth.personal"
        minSdk = 26
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 13
        val origin = providers.environmentVariable("AUTOHEALTH_ORIGIN").orNull.orEmpty()
        require(origin.isEmpty() || origin.matches(Regex("https://[a-zA-Z0-9.-]+(:[0-9]+)?")))
        buildConfigField("String", "DEFAULT_ORIGIN", "\"$origin\"")
        versionName = "0.1.2"
    }
    val releaseStore = System.getenv("AUTOHEALTH_KEYSTORE")
    if (releaseStore != null) {
        signingConfigs.create("personal") {
            storeFile = file(releaseStore)
            storePassword = System.getenv("AUTOHEALTH_STORE_PASSWORD")
            keyAlias = System.getenv("AUTOHEALTH_KEY_ALIAS")
            keyPassword = System.getenv("AUTOHEALTH_KEY_PASSWORD")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { if (releaseStore != null) signingConfig = signingConfigs.getByName("personal") }
    }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
}
