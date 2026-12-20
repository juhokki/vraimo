import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing credentials live in the gitignored android/local.properties (vraimo.* keys).
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val releaseStoreFile: String? = localProps.getProperty("vraimo.storeFile")

android {
    namespace = "app.vraimo"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // Android Lint (./gradlew lint): any warning fails the build; the exceptions are in lint.xml.
    lint {
        lintConfig = file("lint.xml")
        warningsAsErrors = true
        abortOnError = true
        checkReleaseBuilds = true
    }

    defaultConfig {
        applicationId = "app.vraimo"
        minSdk = 34
        targetSdk = 37
        versionCode = 7
        versionName = "0.7.0"
    }

    signingConfigs {
        create("release") {
            releaseStoreFile?.let { storeFile = file(it) }
            storePassword = localProps.getProperty("vraimo.storePassword")
            keyAlias = localProps.getProperty("vraimo.keyAlias")
            keyPassword = localProps.getProperty("vraimo.keyPassword")
        }
    }

    buildTypes {
        release {
            // Without credentials (e.g. a fresh checkout) the release APK is built unsigned.
            if (releaseStoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.tv.material)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
}
