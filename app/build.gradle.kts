plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.willy.mailbrief"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.willy.mailbrief"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Fixed signing key from the CI secret, so the signature hash registered in Azure stays the same.
    signingConfigs {
        getByName("debug") {
            System.getenv("MAILBRIEF_KEYSTORE")?.let { path ->
                storeFile = file(path)
                storePassword = System.getenv("MAILBRIEF_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MAILBRIEF_KEY_ALIAS") ?: "mailbrief"
                keyPassword = System.getenv("MAILBRIEF_KEYSTORE_PASSWORD")
            }
        }
    }

    // standard: sideload-safe APK (no sensitive permissions). managed: adds the Outlook-app
    // notification mode, for distribution through Intune / Managed Google Play only.
    flavorDimensions += "dist"
    productFlavors {
        create("standard") { dimension = "dist"; isDefault = true }
        create("managed") { dimension = "dist"; versionNameSuffix = "-managed" }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md", "META-INF/LICENSE.txt", "META-INF/NOTICE.txt", "META-INF/mailcap.default", "META-INF/mimetypes.default")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    // Compose (settings app)
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Home-screen widget
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    // Background scheduler
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Storage
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Microsoft 365 / Outlook connector
    implementation("com.microsoft.identity.client:msal:5.10.0")

    // Networking + JSON
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // POP3 / IMAP / SMTP (JavaMail for Android)
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")

    // Tests
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
