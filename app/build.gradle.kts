import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlinter)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

// Release signing is driven by a gitignored keystore.properties at the repo root
// (see keystore.properties.example). When absent — local dev, CI without secrets —
// release falls back to the debug key so the build still works.
val keystorePropsFile = rootProject.file("keystore.properties")
val hasReleaseSigning = keystorePropsFile.exists()
val keystoreProps =
    Properties().apply {
        if (hasReleaseSigning) FileInputStream(keystorePropsFile).use { load(it) }
    }

android {
    namespace = "com.zangetsu101.pass"
   // androidx.biometric 1.4.0-alpha07 requires compileSdk 36.1+;
   // use 37 while still targeting Android 16 behavior via targetSdk 36.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.zangetsu101.pass"
        minSdk = 26
        targetSdk = 36
        // Keep the literal versionName: .github/scripts/version-name.sh reads it.
        versionCode = 5
        versionName = "0.4.0"
        // CI sets a YYMMDDHH versionCode, so that each stable and nightly build upgrades
        // the one before it. See .github/workflows/build-apk.yml.
        providers.gradleProperty("versionCode").orNull?.let { versionCode = it.toInt() }
        providers.gradleProperty("versionName").orNull?.let { versionName = it }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    packaging {
        resources {
            excludes += "OSGI-INF/**"
            excludes += "META-INF/versions/9/OSGI-INF/**"
            excludes += "META-INF/ECLIPSE_.*"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "about_files/**"
            excludes += "plugin.properties"
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig =
                if (hasReleaseSigning) {
                    signingConfigs.getByName("release")
                } else {
                    signingConfigs.getByName("debug")
                }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.useJUnitPlatform()
            it.jvmArgs(
                "--add-opens", "java.base/java.security=ALL-UNNAMED",
                "--add-opens", "java.base/java.lang=ALL-UNNAMED",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

}

configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.bouncycastle" && requested.name == "bcpg-jdk18on") {
            useVersion("1.84")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    // Compose
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(composeBom)
    testImplementation(libs.androidx.compose.ui.test.junit4)

    // Navigation 3
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)

    // Lifecycle
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.hilt.lifecycle.viewmodel.compose)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Autofill inline suggestions
    implementation(libs.androidx.autofill)

    // Biometric
    implementation(libs.androidx.biometric)

    // Credentials
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)

    // Git
    implementation(libs.jgit)
    implementation(libs.jgit.ssh.apache) {
        exclude(group = "org.apache.sshd", module = "sshd-sftp")
    }

    // OpenPGP
    implementation(libs.pgpainless.core)

    // Fuzzy search
    implementation(libs.commons.text)

    // Serialization
    implementation(libs.kotlinx.serialization.json)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.vintage.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotest.property)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(composeBom)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xannotation-default-target=param-property")
    }
}
