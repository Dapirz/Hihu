import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release key lives outside the repository. keystore.properties (ignored) names the file and
// its password; without it, release builds come out unsigned and will not install.
val signing = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
    Properties().apply { file.inputStream().use(::load) }
}

android {
    namespace = "app.hihu"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.hihu"
        minSdk = 29
        targetSdk = 36
        versionCode = 44
        versionName = "1.28.0"
    }

    signingConfigs {
        if (signing != null) {
            create("release") {
                // Next to keystore.properties, like the file itself, when the path is relative.
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Its own package, so a debug build never collides with the release-signed app.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipeExtractor uses Java APIs that older Android versions lack.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures { compose = true }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Kuromoji's 33 MB dictionary stays out of the APK: state.JapaneseReadings fetches it when needed.
        resources.excludes += "/com/atilika/kuromoji/ipadic/*.bin"
        // Both Kuromoji jars carry the same license and notice; one copy of each is kept.
        resources.pickFirsts += "/META-INF/{LICENSE,NOTICE,CONTRIBUTORS}.md"
    }
}

dependencies {
    implementation(project(":views"))
    implementation(project(":music:local"))
    implementation(project(":music:youtube"))
    implementation(project(":music:lrclib"))
    implementation(project(":music:spotify"))
    implementation(libs.media3.exoplayer)
    // Live broadcasts come as HLS, a list of short pieces that keeps growing.
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    coreLibraryDesugaring(libs.desugar)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
}
