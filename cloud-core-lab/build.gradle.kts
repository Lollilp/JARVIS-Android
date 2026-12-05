plugins {
    id("com.android.application")
}

val modelAssets = rootProject.file(providers.gradleProperty("cloudCoreAssets").orNull
    ?: error("Pass -PcloudCoreAssets=<directory containing only ru-vosk>"))
require(modelAssets.list()?.toSet() == setOf("ru-vosk") &&
    modelAssets.resolve("ru-vosk/am/final.mdl").isFile) {
    "Expected only the pinned ru-vosk model under cloudCoreAssets"
}

android {
    namespace = "com.desmond.cloudcore"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.desmond.cloudcore.lab"
        minSdk = 32
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(modelAssets)
    buildTypes.getByName("debug").isDebuggable = false
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
