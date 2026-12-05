import javax.inject.Inject
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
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
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val compiler: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val source: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val dictionary: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        execOperations.exec {
            commandLine("python3", compiler.get().asFile, source.get().asFile, dictionary.get().asFile,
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
        versionCode = 5
        versionName = "0.1.3"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(modelAssets)
    sourceSets.getByName("test").resources.srcDir("commands/holdout")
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

val compileCommandLibrary = tasks.register<CompileCommandLibrary>("compileCommandLibrary") {
    compiler.set(layout.projectDirectory.file("commands/build_library.py"))
    source.set(layout.projectDirectory.file("commands/library.json"))
    dictionary.set(layout.projectDirectory.file("commands/ru-morphology.json"))
    outputDir.set(layout.buildDirectory.dir("generated/commandLibrary/assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(compileCommandLibrary, CompileCommandLibrary::outputDir)
}

dependencies {
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
