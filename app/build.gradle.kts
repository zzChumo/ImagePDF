import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun resolveReleaseSigningPassword(gpgFile: File): String? {
    System.getenv("ANDROID_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }?.let { return it }
    if (!gpgFile.exists()) return null
    val needsReleaseSigning = gradle.startParameter.taskNames.any { task ->
        task.contains("release", ignoreCase = true) ||
            task.contains("bundle", ignoreCase = true) ||
            task.equals("build", ignoreCase = true) ||
            task.endsWith(":build", ignoreCase = true)
    }
    if (!needsReleaseSigning) return null

    return runCatching {
        val process = ProcessBuilder("gpg", "--batch", "--quiet", "--decrypt", gpgFile.absolutePath)
            .redirectErrorStream(false)
            .start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        if (process.waitFor() == 0) {
            text.lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.removePrefix("Password:")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }.getOrNull()
}

android {
    namespace = "app.ImagePDF"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.ImagePDF"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "0.1-Release"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val keystoreFile = file("/home/dsh/test/apk-keystore/dtmf-release.keystore")
    val gpgPasswordFile = file("/home/dsh/test/apk-keystore/psw.txt.gpg")
    val releasePassword = resolveReleaseSigningPassword(gpgPasswordFile)

    signingConfigs {
        if (keystoreFile.exists() && releasePassword != null) {
            create("release") {
                storeFile = keystoreFile
                storeType = "PKCS12"
                storePassword = releasePassword
                keyAlias = "dtmfpwd"
                keyPassword = releasePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let {
                signingConfig = it
            }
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)
    implementation(libs.jp2.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
