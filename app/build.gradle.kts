import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: a persistent personal key is REQUIRED for release builds so that updates
// keep the same signature (and keep the local index). Both files are git-ignored:
//   keystore/offlinesearch.jks  +  keystore.properties
// Generate once with tools/gen-keystore.sh and back both up. Debug builds keep the debug key.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "io.github.muqadarali.offlinesearch"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.muqadarali.offlinesearch"
        minSdk = 33
        targetSdk = 35
        versionCode = 5
        versionName = "0.4.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Personal build for an arm64 phone: drop the 3 other ABIs (~35MB of ML Kit .so files).
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // R8 on (Android skills: r8-analyzer). Keep rules in proguard-rules.pro cover
            // ML Kit and PdfBox; release APK still needs one smoke pass on-device (P6).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/*.kotlin_module",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                // PdfBox pulls BouncyCastle; its 7MB of pqc property tables are unused for text
                // extraction (only encrypted/signed PDFs need them, and those fail soft).
                "org/bouncycastle/**",
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    implementation(libs.work.ktx)
    implementation(libs.exifinterface)
    implementation(libs.mlkit.text)
    implementation(libs.pdfbox)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// Fail fast with an actionable message instead of silently producing an unsigned APK.
gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any { it.name.contains("Release") && (it.name.startsWith("assemble") || it.name.startsWith("bundle")) }
    if (wantsRelease && !keystorePropsFile.exists()) {
        throw GradleException(
            "Release signing is not configured. Run tools/gen-keystore.sh once (creates " +
                "keystore/offlinesearch.jks + keystore.properties, both git-ignored) and back them up.",
        )
    }
}
