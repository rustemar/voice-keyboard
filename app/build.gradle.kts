import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ARM64 shares the ONNX reader between GigaAM and Silero. Other ABIs need the ORT export.
abstract class PreviewSpeechAssets : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val merged: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val silero: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val packer: RegularFileProperty
    @get:Input abstract val includeOrt: Property<Boolean>
    @get:Inject abstract val runner: ExecOperations
    @get:OutputDirectory abstract val result: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations

    @TaskAction fun assemble() {
        files.sync {
            from(merged) {
                exclude("glide/*.tsv")
                if (!includeOrt.get()) exclude("silero_vad.ort")
            }
            from(silero)
            into(result)
        }
        runner.exec {
            commandLine("python3", packer.get().asFile, merged.dir("glide").get().asFile, result.dir("glide").get().asFile)
        }
    }
}

val speechRuntimeTemplate = configurations.create("speechRuntimeTemplate") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val speechRuntimeModel = rootProject.file("app/src/main/assets/silero_vad.ort")
val speechRuntimeWorkDir = providers.gradleProperty("speechRuntimeWorkDir")
    .orElse(rootProject.file("external/onnxruntime").absolutePath)
    .map { rootProject.file(it).absolutePath }
val speechRuntimeOutput = rootProject.file("build/onnxruntime/onnxruntime-reduced.aar")
val speechRuntimeToolsDir = providers.gradleProperty("speechRuntimeToolsDir")
val localPreviewAbis = if (providers.gradleProperty("localPreviewArm64").orNull == "true")
    setOf("arm64-v8a") else setOf("arm64-v8a", "x86_64")
val localPreviewRuntime = providers.gradleProperty("localPreviewRuntimeAar").orNull?.let {
    require(localPreviewAbis == setOf("arm64-v8a")) { "The preview runtime requires -PlocalPreviewArm64=true" }
    require(!providers.gradleProperty("speechRuntimeAar").isPresent) { "Select one speech runtime" }
    rootProject.file(it).also { aar -> require(aar.isFile) { "Missing preview AAR. See tools/local-asr/gigaam." } }
}

fun speechRuntimeArguments(command: String): List<String> = buildList {
    addAll(listOf("python3", rootProject.file("tools/onnxruntime/build.py").absolutePath,
        command, "--work-dir", speechRuntimeWorkDir.get(), "--model", speechRuntimeModel.absolutePath))
    speechRuntimeToolsDir.orNull?.let { addAll(listOf("--tools-dir", it)) }
}

tasks.register<Exec>("prepareSpeechRuntime") {
    group = "build setup"
    description = "Download and verify the pinned speech runtime sources and build tools."
    inputs.files(rootProject.fileTree("tools/onnxruntime") { exclude("**/__pycache__/**", "**/*.pyc") })
    inputs.file(speechRuntimeModel)
    inputs.file(rootProject.file("tools/local-asr/gigaam/required_operators.config"))
    // Gradle creates declared output directories before Exec. Keep the new work directory
    // empty so the source preparer's guard can reject unrelated existing content.
    outputs.dir(speechRuntimeWorkDir)
    outputs.file(speechRuntimeWorkDir.map { file("$it/prepared.json") })
    outputs.file(speechRuntimeWorkDir.map { file("$it/source-manifest.json") })
    commandLine(speechRuntimeArguments("prepare"))
}

tasks.register<Exec>("buildSpeechRuntime") {
    group = "build"
    description = "Build the four-ABI speech runtime from prepared sources without network access."
    inputs.files(rootProject.fileTree("tools/onnxruntime") { exclude("**/__pycache__/**", "**/*.pyc") })
    inputs.file(speechRuntimeModel)
    inputs.file(rootProject.file("tools/local-asr/gigaam/required_operators.config"))
    inputs.files(speechRuntimeTemplate)
    outputs.file(speechRuntimeOutput)
    outputs.file(speechRuntimeOutput.resolveSibling("${speechRuntimeOutput.name}.receipt.json"))
    doFirst {
        val sdk = android.sdkDirectory
        val ndk = providers.gradleProperty("speechRuntimeNdk").orNull
            ?: sdk.resolve("ndk/29.0.14206865").absolutePath
        commandLine(speechRuntimeArguments("build") + listOf(
            "--template-aar", speechRuntimeTemplate.singleFile.absolutePath,
            "--output", speechRuntimeOutput.absolutePath,
            "--android-sdk", sdk.absolutePath, "--android-ndk", ndk,
            "--jobs", providers.gradleProperty("speechRuntimeJobs").getOrElse("2")
        ))
    }
}

android {
    namespace = "com.tyraen.voicekeyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tyraen.voicekeyboard"
        minSdk = 24
        targetSdk = 34
        versionCode = 111
        versionName = "2.5.0"
        buildConfigField("boolean", "GLIDE_PREVIEW", "false")
        buildConfigField("boolean", "COMBINED_KEYBOARD", "false")
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: rootProject.file("release-keystore.jks").absolutePath
            val keystorePassword = System.getenv("KEYSTORE_PASSWORD")
            val signingKeyAlias = System.getenv("KEY_ALIAS")
            val signingKeyPassword = System.getenv("KEY_PASSWORD")

            // Empty, not just missing: CI expands absent secrets (fork PRs) to "" and the
            // keystore file itself may be missing on a clean clone or a third-party build server.
            if (!keystorePassword.isNullOrBlank() && !signingKeyAlias.isNullOrBlank() &&
                !signingKeyPassword.isNullOrBlank() && file(keystorePath).exists()
            ) {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    // The dependency-metadata block AGP embeds in the signing block is meant for Play; F-Droid's
    // scanner flags it, and nobody else reads it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "VoiceKeyboard.apk"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Without credentials the release build stays unsigned instead of failing at
            // packaging; that is what F-Droid and a clean clone need. findByName, not getByName:
            // F-Droid's build server strips the signingConfigs block above before building, and
            // getByName on the then-missing config throws at configuration time.
            signingConfig = signingConfigs.findByName("release")?.takeIf { it.storeFile != null }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildTypes.create("noiseLocal") {
        initWith(buildTypes.getByName("release"))
        applicationIdSuffix = ".noisetest"
        versionNameSuffix = providers.gradleProperty("localTestVersionSuffix")
            .getOrElse("-noise-local.2")
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += listOf("release")
    }
    buildTypes.create("localPreview") {
        initWith(buildTypes.getByName("release"))
        proguardFile("src/localPreview/recognition.pro")
        signingConfig = null
        matchingFallbacks += listOf("release")
        ndk.abiFilters += localPreviewAbis
    }
    sourceSets.getByName("release").apply {
        java.srcDir("src/localPreview/java")
        resources.srcDir("src/localPreview/resources")
        res.srcDir("src/localPreview/res")
        assets.srcDirs("src/glidePreview/assets", "src/localPreview/assets")
        jniLibs.srcDir(rootProject.file("build/local-asr/jniLibs"))
    }
    sourceSets.getByName("testRelease").java.srcDirs("src/testLocalPreview/java", "src/testGlidePreview/java")
    sourceSets.getByName("localPreview").assets.srcDir("src/glidePreview/assets")
    sourceSets.getByName("testLocalPreview").java.srcDir("src/testGlidePreview/java")
    sourceSets.getByName("localPreview").jniLibs.srcDir(rootProject.file("build/local-asr/jniLibs"))
    buildTypes.create("setupPreview") {
        initWith(buildTypes.getByName("release"))
        applicationIdSuffix = ".setuppreview"
        versionNameSuffix = "-setup.1"
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += listOf("release")
    }
    buildTypes.create("audioTest") {
        initWith(buildTypes.getByName("release"))
        applicationIdSuffix = ".audiotest"
        versionNameSuffix = "-audio-test.1"
        matchingFallbacks += listOf("release")
        // Installs beside the keyboard. CI uses the developer key; local builds without
        // release credentials use the debug key and cannot replace the published test APK.
        signingConfig = signingConfigs.findByName("release")?.takeIf { it.storeFile != null }
            ?: signingConfigs.getByName("debug")
    }
    // Set flags after initWith so the server-only audio and setup test builds stay independent.
    for (name in listOf("release", "localPreview")) {
        buildTypes.getByName(name).apply {
            buildConfigField("boolean", "GLIDE_PREVIEW", "true")
            buildConfigField("boolean", "COMBINED_KEYBOARD", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    packaging {
        // Extract the aligned ONNX libraries for 16 KB page support on this AGP version.
        jniLibs.useLegacyPackaging = true
        // The source build already strips these with the pinned NDK; retain its exact bytes.
        jniLibs.keepDebugSymbols += setOf("**/libonnxruntime.so", "**/libonnxruntime4j_jni.so", "**/libvkwhisper.so", "**/libvktinyasr.so")
    }
}

androidComponents {
    // The test variant includes native engines for every selected ABI.
    beforeVariants(selector().withBuildType("localPreview")) { it.minSdk = 29 }
    onVariants(selector().withBuildType("localPreview")) { variant ->
        variant.outputs.forEach {
            it.versionName.set("2.0.0-alpha.3")
            it.versionCode.set(92)
        }
    }
    onVariants { variant ->
        if (variant.name !in listOf("localPreview", "release")) return@onVariants
        val release = variant.name == "release"
        variant.androidResources.aaptAdditionalParameters.addAll("-c", "ar,be,cs,de,el,en,es,fa,fi,fr,hi,it,ja,ko,nl,pl,pt,ru,tr,zh")
        variant.packaging.dex.useLegacyPackaging.set(true)
        if (release) variant.packaging.jniLibs.excludes.addAll("**/x86_64/libvkwhisper.so", "**/x86_64/libvktinyasr.so")
        val prefix = if (release) "release" else "preview"
        val speechAssets = tasks.register<PreviewSpeechAssets>("pack${prefix.replaceFirstChar { it.uppercase() }}AssetsForKeyboard") {
            includeOrt.set(release)
            packer.set(rootProject.layout.projectDirectory.file("tools/glide/pack.py"))
            silero.set(rootProject.layout.projectDirectory.file("tools/onnxruntime/models/silero_vad.onnx"))
        }
        variant.artifacts.use(speechAssets)
            .wiredWithDirectories(PreviewSpeechAssets::merged, PreviewSpeechAssets::result)
            .toTransform(SingleArtifact.ASSETS)
        speechAssets.configure { result.set(layout.buildDirectory.dir("generated/${prefix}SpeechAssets")) }
    }
}

// Build the dictation engines as described in tools/local-asr/README.md. Never ship a keyboard
// that would encounter a missing native library on the first dictation.
tasks.matching { it.name in setOf("mergeLocalPreviewJniLibFolders", "mergeReleaseJniLibFolders") }.configureEach {
    val release = name == "mergeReleaseJniLibFolders"
    val requiredAbis = if (release) setOf("arm64-v8a") else localPreviewAbis
    val reducedRuntime = providers.gradleProperty("speechRuntimeAar").isPresent
    inputs.property("reducedRuntime", reducedRuntime)
    inputs.property("requiredAbis", requiredAbis)
    doFirst {
        check(release || !reducedRuntime) {
            "Omit -PspeechRuntimeAar for localPreview. Its emulator engine needs the full ONNX reader."
        }
        for (abi in requiredAbis) {
            val folder = rootProject.file("build/local-asr/jniLibs/$abi")
            val libraries = folder.listFiles().orEmpty().filter { it.isFile && it.extension == "so" }
            check(libraries.map { it.name }.toSet() == setOf("libvkwhisper.so", "libvktinyasr.so")) {
                "Check the native libraries for $abi. See tools/local-asr/README.md."
            }
        }
    }
}

dependencies {
    add(speechRuntimeTemplate.name, "com.microsoft.onnxruntime:onnxruntime-android:1.24.3@aar")
    val speechRuntimeAar = providers.gradleProperty("speechRuntimeAar").orNull
    if (localPreviewRuntime != null) {
        // Keep the experimental ARM64 AAR out of every other variant, even in a mixed invocation.
        android.buildTypes.forEach { type ->
            val runtime: Any = if (type.name == "localPreview") files(localPreviewRuntime)
                else "com.microsoft.onnxruntime:onnxruntime-android:1.24.3"
            add("${type.name}Implementation", runtime)
        }
    } else if (speechRuntimeAar != null) {
        val runtime = rootProject.file(speechRuntimeAar)
        val dependency = files(runtime)
        if (runtime == speechRuntimeOutput) dependency.builtBy("buildSpeechRuntime")
        implementation(dependency)
    } else {
        implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    }
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    // org.json is part of the Android platform but stubbed in JVM unit tests; bring the real impl
    // so we can test parked-recording (de)serialization off-device.
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

// StringResourcesTest reads both resource trees directly, even for debug builds.
tasks.withType<Test>().matching { it.name in setOf("testLocalPreviewUnitTest", "testReleaseUnitTest") }.configureEach {
    val prefix = if (name == "testReleaseUnitTest") "release" else "preview"
    dependsOn("pack${prefix.replaceFirstChar { it.uppercase() }}AssetsForKeyboard")
    val packed = layout.buildDirectory.dir("generated/${prefix}SpeechAssets/glide")
    systemProperty("glide.packed", packed.get().asFile)
    inputs.dir(packed).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/glidePreview/assets/glide").withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.withType<Test>().configureEach {
    inputs.dir("src/localPreview/res").withPropertyName("modelResources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/main/res").withPropertyName("resources").withPathSensitivity(PathSensitivity.RELATIVE)
}
