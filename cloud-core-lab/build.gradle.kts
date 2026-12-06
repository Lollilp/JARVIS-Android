import java.security.MessageDigest
import java.util.HexFormat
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

val zipformerAssets = rootProject.file(providers.gradleProperty("cloudCoreZipformerAssets").orNull
    ?: error("Pass -PcloudCoreZipformerAssets=<directory containing ru-zipformer>"))
val zipformerFiles = zipformerAssets.resolve("ru-zipformer")
val zipformerHashes = layout.projectDirectory.file("zipformer/SHA256SUMS.txt")
val verifyZipformer = tasks.register("verifyZipformer") {
    inputs.file(zipformerHashes)
    inputs.dir(zipformerAssets)
    doLast {
        val hashes = zipformerHashes.asFile.readLines().associate { line ->
            val (digest, name) = line.split("  ", limit = 2)
            name to digest
        }
        check(zipformerAssets.list()?.toSet() == setOf("ru-zipformer") && zipformerFiles.list()?.toSet() == hashes.keys)
        hashes.forEach { (name, expected) ->
            val checksum = MessageDigest.getInstance("SHA-256")
            zipformerFiles.resolve(name).inputStream().buffered().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    checksum.update(buffer, 0, count)
                }
            }
            check(HexFormat.of().formatHex(checksum.digest()) == expected) { "Unexpected Zipformer asset: $name" }
        }
    }
}
val sherpaNative = layout.buildDirectory.dir("generated/sherpa/native")
val prepareSherpaNative = tasks.register<Sync>("prepareSherpaNative") {
    from(rootProject.file("app/src/main/jniLibs")) {
        include("arm64-v8a/libsherpa-onnx-jni.so", "arm64-v8a/libonnxruntime.so")
    }
    into(sherpaNative)
}
val sherpaNotices = layout.buildDirectory.dir("generated/sherpa/notices")
val prepareSherpaNotices = tasks.register<Sync>("prepareSherpaNotices") {
    into(sherpaNotices)
    into("licenses") {
        from(rootProject.file("third_party/sherpa-onnx/v1.13.4/LICENSE")) {
            rename { "Sherpa-ONNX-Apache-2.0.txt" }
        }
        from(rootProject.file("voice-core-lab/src/main/assets/licenses")) {
            include("ONNX-Runtime-MIT.txt", "ONNX-Runtime-ThirdPartyNotices.txt")
        }
    }
}

android {
    namespace = "com.desmond.cloudcore"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.desmond.cloudcore.lab"
        minSdk = 32
        targetSdk = 36
        versionCode = 16
        versionName = "0.2.4"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(modelAssets)
    sourceSets.getByName("main").assets.srcDir(zipformerAssets)
    sourceSets.getByName("main").assets.srcDir(sherpaNotices.get().asFile)
    sourceSets.getByName("main").jniLibs.srcDir(sherpaNative.get().asFile)
    androidResources.noCompress += "onnx"
    packaging.jniLibs.keepDebugSymbols += setOf("**/libonnxruntime.so", "**/libsherpa-onnx-jni.so")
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

tasks.named("preBuild") {
    dependsOn(verifyZipformer, prepareSherpaNative, prepareSherpaNotices)
}

dependencies {
    // Android 12L (API 32) does not expose Ed25519 in its platform JCA provider.
    implementation("org.bouncycastle:bcprov-jdk18on:1.81")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
    implementation(files(rootProject.file("app/libs/sherpa-onnx-1.13.4-classes.jar")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
