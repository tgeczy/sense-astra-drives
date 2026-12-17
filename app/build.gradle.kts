plugins {
    id("com.android.application")
}

android {
    namespace = "com.extra.han.astradrives"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.extra.han.astradrives"
        minSdk = 31
        targetSdk = 37
        versionCode = 5
        versionName = "1.4"
        buildConfigField("boolean", "SCRATCH", (providers.gradleProperty("astraScratch").orNull == "true").toString())
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            // Personal builds only. Keep this machine's Android key for updates.
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "astra.pro")
        }
    }
    packaging.resources.excludes += setOf("META-INF/versions/**", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

dependencies {
    implementation(project(":sdk"))
    implementation(files(
        rootProject.file("out/deps/jcifs-3.0.6.jar"),
        rootProject.file("out/deps/slf4j-api-1.7.36.jar"),
        rootProject.file("out/deps/slf4j-nop-1.7.36.jar"),
        rootProject.file("out/deps/bcprov-jdk18on-1.85.jar")
    ))
}
