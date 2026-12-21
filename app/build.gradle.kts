import java.util.Properties

plugins {
    id("radiowave.android.application")
    id("radiowave.hilt")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val hasReleaseSigning = keystorePropertiesFile.exists()
val appVersionCode = providers
    .gradleProperty("app.versionCode")
    .orNull
    ?.toIntOrNull()
    ?: 14
val appVersionName = providers
    .gradleProperty("app.versionName")
    .orNull
    ?: "1.0.0-rc1"

android {
    namespace = "de.darksoon.radiowave"

    flavorDimensions += "distribution"

    defaultConfig {
        applicationId = "de.darksoon.radiowave"
        versionCode = appVersionCode
        versionName = appVersionName
    }

    productFlavors {
        create("github") {
            dimension = "distribution"
        }
        create("play") {
            dimension = "distribution"
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // Drops unreferenced resources (library layouts, drawables, styles) and the
            // view classes only those layouts kept alive.
            isShrinkResources = true
            ndk {
                debugSymbolLevel = "FULL"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                // Without keystore.properties a local release build is signed with the debug key.
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-database"))
    implementation(project(":core:core-network"))
    implementation(project(":core:core-data"))
    implementation(project(":core:core-player"))
    implementation(project(":core:core-cast"))
    implementation(project(":core:core-ui"))
    implementation(project(":core:core-podcast"))

    implementation(libs.media3.cast)
    // Shared OkHttpClient (core-network) handed to the homepage-logo image loader.
    implementation(libs.okhttp)
    implementation(libs.google.material)
    
    implementation(project(":feature:feature-home"))
    implementation(project(":feature:feature-browse"))
    implementation(project(":feature:feature-favorites"))
    implementation(project(":feature:feature-player"))
    // Saved tracks (its Hilt ViewModel must be visible in the app graph).
    implementation(project(":feature:feature-savedtracks"))
    implementation(project(":feature:feature-settings"))
    implementation(project(":feature:feature-widget"))
    implementation(project(":feature:feature-podcasts"))
    
    implementation(project(":auto"))
    
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    // Compose Material icons — the compose convention plugin includes this in
    // its bundle as `implementation`, which doesn't propagate to dependents.
    // App itself uses Icons.* directly, so we add it explicitly here.
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.material.icons.extended)
}
