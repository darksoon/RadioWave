plugins {
    id("radiowave.android.library")
    id("radiowave.hilt")
}

android {
    namespace = "de.darksoon.radiowave.core.player"
}

dependencies {
    implementation(project(":core:core-model"))
    implementation(project(":core:core-data"))

    implementation(libs.bundles.media3)
    // Stream-Verbindungen über OkHttp: paralleler IPv4/IPv6-Aufbau und ein Pool, der bei
    // einem Netzwechsel geleert werden kann (Funkloch-Fix 2026-12-14).
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.okhttp)
    implementation(libs.androidx.media)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
}
