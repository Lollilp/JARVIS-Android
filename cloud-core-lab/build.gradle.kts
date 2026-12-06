import javax.inject.Inject
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
}

@CacheableTask
abstract class CompileCommandLibrary : DefaultTask() {
    @get:Input abstract val python: Property<String>
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val compiler: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val source: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val dictionary: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        execOperations.exec {
            commandLine(python.get(), compiler.get().asFile, source.get().asFile, dictionary.get().asFile,
                outputDir.file("command-library.json").get().asFile)
        }
    }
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
        versionCode = 12
        versionName = "0.2.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(modelAssets)
    sourceSets.getByName("test").resources.srcDir("commands/holdout")
    sourceSets.getByName("test").resources.srcDir("commands/updates")
    buildTypes.getByName("debug") {
        val deviceDebug = providers.gradleProperty("cloudCoreDeviceDebug").orNull == "true"
        isDebuggable = deviceDebug
        if (deviceDebug) applicationIdSuffix = ".dev"
    }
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

val compileCommandLibrary = tasks.register<CompileCommandLibrary>("compileCommandLibrary") {
    python.set(providers.gradleProperty("cloudCorePython").orElse("python3"))
    compiler.set(layout.projectDirectory.file("commands/build_library.py"))
    source.set(layout.projectDirectory.file("commands/library.json"))
    dictionary.set(layout.projectDirectory.file("commands/ru-morphology.json"))
    outputDir.set(layout.buildDirectory.dir("generated/commandLibrary/assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(compileCommandLibrary, CompileCommandLibrary::outputDir)
}

dependencies {
    // Android 12L (API 32) does not expose Ed25519 in its platform JCA provider.
    implementation("org.bouncycastle:bcprov-jdk18on:1.81")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
