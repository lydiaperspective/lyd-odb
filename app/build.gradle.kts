plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val releaseKeyPath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val releaseAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val releaseAliasPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val hasReleaseSigning = listOf(releaseKeyPath, releaseKeyPassword, releaseAlias, releaseAliasPassword).all { !it.isNullOrBlank() }

android {
    namespace = "com.lyd.odb"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.lyd.odb"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("lydVersionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("lydVersionName").orElse("0.1.0").get()
    }
    if (hasReleaseSigning) {
        signingConfigs.create("release") {
            storeFile = file(checkNotNull(releaseKeyPath))
            storePassword = releaseKeyPassword
            keyAlias = releaseAlias
            keyPassword = releaseAliasPassword
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
