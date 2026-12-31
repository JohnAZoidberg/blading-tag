import java.time.Instant

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val revision = providers.exec {
    commandLine("git", "rev-parse", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.get().trim().ifEmpty { "unknown" }

android {
    namespace = "app.bladingtag"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bladingtag"
        // 33 for the non-deprecated GATT calls that hand over the value
        // (onCharacteristicChanged(gatt, c, value), writeCharacteristic(c, v, t)).
        minSdk = 33
        targetSdk = 36
        // Keep both channels on the same code so users can return to stable.
        versionCode = 4
        buildConfigField("String", "REVISION", "\"$revision\"")
        buildConfigField("long", "BUILD_TIME", "${Instant.now().epochSecond}L")
        versionName = "0.1.4"
    }

    buildFeatures {
        buildConfig = true
    }

    // GitHub signs the APK after assembly. Local release builds still get the local icon.
    if (providers.gradleProperty("githubRelease").orNull == "true") {
        sourceSets["release"].res.srcDir("src/githubRelease/res")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // android.jar only has stubs of org.json; the real one for SessionJson tests.
    testImplementation("org.json:json:20250517")
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
