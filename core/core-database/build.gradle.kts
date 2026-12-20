plugins {
    id("radiowave.android.library")
    id("radiowave.hilt")
    id("radiowave.android.room")
}

android {
    namespace = "de.darksoon.radiowave.core.database"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core:core-model"))
    
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)

    // Migration tests open a real SQLite database through Robolectric's framework shadow.
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
