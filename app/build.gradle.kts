import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

abstract class PrepareJapaneseModels : DefaultTask() {
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @get:InputFile abstract val fetchScript: RegularFileProperty
    @get:InputFile abstract val checksums: RegularFileProperty
    @get:Inject abstract val execOperations: ExecOperations

    @TaskAction
    fun prepare() {
        execOperations.exec {
            commandLine("bash", fetchScript.get().asFile.absolutePath,
                outputDirectory.get().dir("ja").asFile.absolutePath)
        }
    }
}

val prepareJapaneseModels by tasks.registering(PrepareJapaneseModels::class) {
    group = "build setup"
    description = "Fetch and verify the pinned offline Japanese recognition models"
    fetchScript.set(rootProject.layout.projectDirectory.file("tools/fetch-japanese-deps.sh"))
    checksums.set(layout.projectDirectory.file("src/main/assets/ja/SHA256SUMS"))
    outputDirectory.set(layout.buildDirectory.dir("generated/japaneseAssets"))
}

// Local research resources are opt-in and never added to release builds.
val researchVoiceRes = providers.gradleProperty("jarvisResearchVoiceRes").orNull?.let {
    rootProject.file(it).also { dir -> require(dir.isDirectory) { "Research voice directory missing" } }
}

val coreAlpha = providers.gradleProperty("jarvisCoreAlpha").orNull == "true"
val coreReadOnlyAliases = providers.gradleProperty("jarvisCoreReadOnlyAliases").orNull == "true"
val coreAlpha2 = providers.gradleProperty("jarvisCoreAlpha2").orNull == "true"
val coreContextDialogue = providers.gradleProperty("jarvisCoreContextDialogue").orNull == "true"
val coreBatteryVoice = providers.gradleProperty("jarvisCoreBatteryVoice").orNull == "true"
val coreNaturalReadOnly = providers.gradleProperty("jarvisCoreNaturalReadOnly").orNull == "true"
val coreMemory = providers.gradleProperty("jarvisCoreMemory").orNull == "true"
val corePlanning = providers.gradleProperty("jarvisCorePlanning").orNull == "true"
val coreGoalSession = providers.gradleProperty("jarvisCoreGoalSession").orNull == "true"
val coreControlledExecution = providers.gradleProperty("jarvisCoreControlledExecution").orNull == "true"
val coreContextualExperience = providers.gradleProperty("jarvisCoreContextualExperience").orNull == "true"
val coreOutcomeExperience = providers.gradleProperty("jarvisCoreOutcomeExperience").orNull == "true"
val coreExecutionRecovery = providers.gradleProperty("jarvisCoreExecutionRecovery").orNull == "true"
val coreExecutionOrchestration = providers.gradleProperty("jarvisCoreExecutionOrchestration").orNull == "true"
val coreStrategyOptimization = providers.gradleProperty("jarvisCoreStrategyOptimization").orNull == "true"
val coreSelectiveReplanning = providers.gradleProperty("jarvisCoreSelectiveReplanning").orNull == "true"
val coreAdaptivePlanning = providers.gradleProperty("jarvisCoreAdaptivePlanning").orNull == "true"
val coreGoalDependencyRisk = providers.gradleProperty("jarvisCoreGoalDependencyRisk").orNull == "true"
val coreGoalDecomposition = providers.gradleProperty("jarvisCoreGoalDecomposition").orNull == "true"
val coreMemoryIntegration = providers.gradleProperty("jarvisCoreMemoryIntegration").orNull == "true"
val coreConfirmedAction = providers.gradleProperty("jarvisCoreConfirmedAction").orNull == "true"
// Diagnostic control reproduces the former strip pipeline only in the isolated Alpha2 build.
val coreAlpha2StripControl = providers.gradleProperty("jarvisCoreAlpha2StripControl").orNull == "true"
require(!coreAlpha2StripControl || coreAlpha2) { "Strip control requires Alpha2" }
require(!coreAlpha2 || (coreAlpha && coreReadOnlyAliases)) {
    "Core Alpha2 requires the isolated Core profile and read-only aliases"
}
require(!coreReadOnlyAliases || coreAlpha) { "Read-only aliases require the isolated Core profile" }
require(!coreContextDialogue || coreAlpha) { "Context dialogue requires the isolated Core profile" }
require(!coreBatteryVoice || coreAlpha) { "Battery voice requires the isolated Core profile" }
require(!coreNaturalReadOnly || coreAlpha) { "Natural read-only commands require the isolated Core profile" }
require(!coreMemory || coreAlpha) { "Personalization memory requires the isolated Core profile" }
require(!corePlanning || coreAlpha) { "Phone departure planning requires the isolated Core profile" }
require(!coreGoalSession || (coreAlpha2 && corePlanning)) { "Goal Session requires Alpha2 and phone departure planning" }
require(!coreContextualExperience || coreOutcomeExperience) {
    "Contextual Experience requires Outcome Experience"
}
require(!coreOutcomeExperience || (coreMemoryIntegration && coreExecutionRecovery)) {
    "Outcome Experience requires Goal Memory Integration and Execution Recovery"
}
require(!coreExecutionRecovery || coreExecutionOrchestration) { "Execution Recovery requires Execution Orchestration" }
require(!coreExecutionOrchestration || coreControlledExecution) { "Execution Orchestration requires Controlled Execution" }
require(!coreControlledExecution || coreStrategyOptimization) { "Controlled Execution requires Strategy Optimization" }
require(!coreStrategyOptimization || coreSelectiveReplanning) { "Strategy Optimization requires Selective Replanning" }
require(!coreSelectiveReplanning || coreAdaptivePlanning) { "Selective Replanning requires Adaptive Planning" }
require(!coreAdaptivePlanning || coreGoalDependencyRisk) { "Adaptive Planning requires goal dependency and risk analysis" }
require(!coreGoalDependencyRisk || coreGoalDecomposition) { "Goal dependency and risk analysis requires Goal Decomposition" }
require(!coreGoalDecomposition || coreGoalSession) { "Goal decomposition requires Goal Session" }
require(!coreMemoryIntegration || (coreGoalSession && coreMemory)) {
    "Goal memory integration requires Goal Session and personal memory"
}
require(!coreConfirmedAction || (coreAlpha && corePlanning)) {
    "Confirmed actions require phone departure planning in the isolated Core profile"
}
require(!coreAlpha || providers.gradleProperty("jarvisTelegramEnabled").orNull != "true") {
    "Core Alpha must have Telegram paused"
}
require(!coreAlpha || researchVoiceRes == null) {
    "Distributed Core Alpha must not include Denis research resources"
}

android {
    namespace = "com.desmond.gptwake"
    // 37 is required by compose.ui 1.12.0-beta02, which material3 1.5.0-alpha24 depends on.
    // targetSdk deliberately stays at 36 — this is a compile-time requirement, not a
    // behaviour opt-in.
    compileSdk = 37

    defaultConfig {
        // Core development profile: Telegram is paused unless explicitly enabled for legacy regression tests.
        buildConfigField("boolean", "TELEGRAM_ENABLED",
            (providers.gradleProperty("jarvisTelegramEnabled").orNull == "true").toString())
        buildConfigField("boolean", "DENIS_RESEARCH_ENABLED", "false")
        buildConfigField("boolean", "CORE_READONLY_ALIASES", coreReadOnlyAliases.toString())
        buildConfigField("boolean", "CORE_CONTEXT_DIALOGUE", coreContextDialogue.toString())
        buildConfigField("boolean", "CORE_BATTERY_VOICE", coreBatteryVoice.toString())
        buildConfigField("boolean", "CORE_NATURAL_READ_ONLY", coreNaturalReadOnly.toString())
        buildConfigField("boolean", "CORE_MEMORY", coreMemory.toString())
        buildConfigField("boolean", "CORE_PLANNING", corePlanning.toString())
        buildConfigField("boolean", "CORE_GOAL_SESSION", coreGoalSession.toString())
        buildConfigField("boolean", "CORE_GOAL_DECOMPOSITION", coreGoalDecomposition.toString())
        buildConfigField("boolean", "CORE_GOAL_DEPENDENCY_RISK", coreGoalDependencyRisk.toString())
        buildConfigField("boolean", "CORE_ADAPTIVE_PLANNING", coreAdaptivePlanning.toString())
        buildConfigField("boolean", "CORE_SELECTIVE_REPLANNING", coreSelectiveReplanning.toString())
        buildConfigField("boolean", "CORE_CONTROLLED_EXECUTION", coreControlledExecution.toString())
        buildConfigField("boolean", "CORE_CONTEXTUAL_EXPERIENCE", coreContextualExperience.toString())
        buildConfigField("boolean", "CORE_OUTCOME_EXPERIENCE", coreOutcomeExperience.toString())
        buildConfigField("boolean", "CORE_EXECUTION_RECOVERY", coreExecutionRecovery.toString())
        buildConfigField("boolean", "CORE_EXECUTION_ORCHESTRATION", coreExecutionOrchestration.toString())
        buildConfigField("boolean", "CORE_STRATEGY_OPTIMIZATION", coreStrategyOptimization.toString())
        buildConfigField("boolean", "CORE_MEMORY_INTEGRATION", coreMemoryIntegration.toString())
        buildConfigField("boolean", "CORE_CONFIRMED_ACTION", coreConfirmedAction.toString())
        applicationId = when {
            coreAlpha2 -> "com.desmond.gptwake.jarvis24corebeta63alpha2"
            coreAlpha -> "com.desmond.gptwake.jarvis24corebeta63"
            else -> "com.desmond.gptwake.jarvis24communicationsbeta6"
        }
        minSdk = 32
        targetSdk = 36
        versionCode = if (coreAlpha2) 49 else 48
        versionName = when {
            coreAlpha2 -> "2.4-core-beta6.3-alpha2"
            coreAlpha -> "2.4-core-beta6.3-alpha1"
            else -> "2.4-core-beta6.3-dev"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    androidResources {
        noCompress += listOf("onnx", "ort", "txt", "phone")
    }

    // TDLib is built by the pinned native build script before Gradle runs.
    // AGP requires a concrete File here, not a Provider<Directory>.
    sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/tdlib/java").get().asFile)
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/tdlib/jniLibs").get().asFile)
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/tdlib/assets").get().asFile)
    researchVoiceRes?.let { sourceSets.getByName("debug").res.srcDir(it) }
    if (coreAlpha2) {
        sourceSets.getByName("release").res.srcDir("src/alpha2/res")
        sourceSets.getByName("debug").res.srcDir("src/alpha2/res")
    }
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("tools/fixtures/japanese"))
    sourceSets.getByName("androidTest").java.srcDir(rootProject.file("tools/voice-stability"))
    providers.gradleProperty("voiceStabilityFixtures").orNull?.let { fixtureDirectory ->
        sourceSets.getByName("androidTest").assets.srcDir(rootProject.file(fixtureDirectory))
    }

    // Instrument the exact non-debuggable APK distributed for the benchmark.
    if (providers.gradleProperty("voiceBenchmarkReleaseTests").orNull == "true") {
        testBuildType = "release"
    }
    sourceSets.getByName("test").java.srcDir(rootProject.file("tools/voice-stability"))

    buildFeatures {
        buildConfig = true
        viewBinding = false
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Test-only: use the canonical Maven Central endpoint for Robolectric runtime jars.
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        getByName("debug") {
            // Not in git. Its only purpose is a stable debug signature so `adb install -r` keeps
            // working across rebuilds on a test device; a fresh clone simply falls back to the
            // SDK's own debug key.
            val ks = rootProject.file("debug.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "android"
                keyAlias = "probe"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DENIS_RESEARCH_ENABLED", (researchVoiceRes != null).toString())
            applicationIdSuffix = ".dev"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Deliberately left unsigned. CI signs with apksigner using the release keystore held
            // in repository secrets, so no signing material ever lives in this repo.
        }
    }

    packaging {
        resources.merges += listOf("META-INF/LICENSE.md", "META-INF/CONTRIBUTORS.md")
        jniLibs {
            useLegacyPackaging = false
            // Preserve the exact pinned source ELF, not a newly accepted stripped hash.
            if (coreAlpha2 && !coreAlpha2StripControl) {
                keepDebugSymbols += "**/arm64-v8a/libonnxruntime.so"
            }
        }
    }
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareJapaneseModels,
        PrepareJapaneseModels::outputDirectory)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":hybrid-core"))
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    // Kotlin API and native .so both come from the same sherpa-onnx v1.13.4 AAR.
    // The Kotlin Gradle plugin supplies kotlin-stdlib; pinning it here would risk a
    // version skew against the compiler.
    implementation(files("libs/sherpa-onnx-1.13.4-classes.jar"))
    // Offline Japanese kanji readings; includes the IPADIC dictionary in the APK.
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")

    // Compose, on the ALPHA BOM (-> material3 1.5.0-alpha24, compose.ui 1.12.0-beta02).
    //
    // This is deliberate and it is the only way to get Material 3 Expressive. On stable
    // material3 1.4.0 every Expressive entry point is Kotlin-`internal` and unusable from
    // app code: MaterialExpressiveTheme, MotionScheme, MaterialTheme.motionScheme, and the
    // increased shape scale (name-mangled `getLargeIncreased$material3`). Only the flexible
    // app bars are public there.
    //
    // The cost is that these APIs move: ButtonGroup and friends shipped in 1.4.0-alpha18 and
    // were removed again before 1.4.0-beta01. Pin the BOM and read the release notes before
    // bumping it.
    implementation(platform("androidx.compose:compose-bom-alpha:2026.07.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")

    // Morph and RoundedPolygon live here, not in material3 — MaterialShapes only supplies the
    // named presets. Pinned above the 1.0.1 that material3 resolves to.
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.core:core:1.17.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("org.mockito:mockito-core:5.23.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // The Views stack (appcompat, com.google.android.material, constraintlayout) is gone along
    // with MainActivity.java and activity_main.xml. Nothing in the app references it any more.
}
