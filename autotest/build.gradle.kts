// Test client for the Android Auto browse tree. Only included with -Pradiowave.autotest=true
// (see settings.gradle.kts and .github/workflows/auto-browse-test.yml). It runs as its own app,
// so it reaches RadioWaveAutoService over a real cross-process binder, like Android Auto.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "de.darksoon.radiowave.autotest"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.darksoon.radiowave.autotest"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
    }
}

dependencies {
    androidTestImplementation(libs.media3.session)
    androidTestImplementation(libs.androidx.media)
    androidTestImplementation(libs.junit)
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
