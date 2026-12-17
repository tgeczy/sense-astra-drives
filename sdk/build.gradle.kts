plugins {
    id("com.android.library")
}

// The source in out/sdk is a generated, patched copy of the pinned SDK.
// Keep the SDK submodule and any developer checkout pristine.
android {
    namespace = "dev.emassey0135.braillesense"
    compileSdk = 37
    defaultConfig {
        minSdk = 28
        consumerProguardFiles(rootProject.file("braillesense-sdk/consumer-rules.pro"))
    }
    buildFeatures { aidl = true }
    sourceSets.getByName("main") {
        val src = rootProject.file("out/sdk")
        manifest.srcFile(src.resolve("AndroidManifest.xml"))
        aidl.srcDir(src.resolve("aidl"))
        java.srcDir(src.resolve("java"))
        kotlin.directories.add(src.resolve("kotlin").absolutePath)
        assets.srcDir(rootProject.file("out/tables"))
        jniLibs.srcDir(rootProject.file("out/jniLibs"))
    }
}
