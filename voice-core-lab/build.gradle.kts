plugins {
    id("com.android.application")
}

val voiceCoreAssets = providers.gradleProperty("voiceCoreAssets").orNull
    ?: error("Pass -PvoiceCoreAssets=<prepared lab asset directory>")

android {
    namespace = "com.desmond.voicecore"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.desmond.voicecore.lab"
        minSdk = 32
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(rootProject.file(voiceCoreAssets))
    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("app/src/main/jniLibs"))
    buildTypes.getByName("debug").isDebuggable = false
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
    implementation(files(rootProject.file("app/libs/sherpa-onnx-1.13.4-classes.jar")))
    testImplementation("junit:junit:4.13.2")
}
