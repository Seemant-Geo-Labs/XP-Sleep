import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.seemantgeolabs.xpsleep"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.seemantgeolabs.xpsleep"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testCoverage { jacocoVersion = "0.8.14" }
    androidResources { noCompress += "tflite" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug {
            val measure = providers.gradleProperty("coverage").orNull == "true"
            enableUnitTestCoverage = measure
            enableAndroidTestCoverage = measure
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        create("preview") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

val pitest by configurations.creating
val jacocoCli by configurations.creating

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi"
        )
    }
}

dependencies {
    pitest("org.pitest:pitest-command-line:1.19.6")
    jacocoCli("org.jacoco:org.jacoco.cli:0.8.14:nodeps") { isTransitive = false }
    val bom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    implementation("com.google.crypto.tink:tink-android:1.24.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.register<JavaExec>("mutationTest") {
    group = "verification"
    description = "Run PIT with the debug JVM tests and all XP-Sleep classes."
    dependsOn("testDebugUnitTest")
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    classpath = pitest
    maxHeapSize = "512m"
    doFirst {
        val test = tasks.named<Test>("testDebugUnitTest").get()
        val paths = layout.buildDirectory.file("pitest-classpath.txt").get().asFile
        val classes = layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile
        paths.writeText((listOf(classes) + test.classpath.files).joinToString("\n") { it.absolutePath })
        args("--classPathFile", paths, "--reportDir", layout.buildDirectory.dir("reports/pitest").get().asFile,
            "--mutableCodePaths", "*kotlin-classes*debug",
            "--sourceDirs", file("src/main/java"), "--targetClasses", "com.seemantgeolabs.xpsleep.*",
            "--targetTests", "com.seemantgeolabs.xpsleep.*Test", "--threads", "2",
            "--jvmArgs=-Xmx512m,-XX:ActiveProcessorCount=2",
            "--outputFormats", "XML,HTML", "--timestampedReports", "false")
    }
}

tasks.register<JavaExec>("combinedCoverage") {
    group = "verification"
    description = "Report all Kotlin classes against JaCoCo JVM and Android test executions."
    mainClass.set("org.jacoco.cli.internal.Main")
    classpath = jacocoCli
    val output = layout.buildDirectory.dir("reports/combinedCoverage")
    doFirst {
        val primary = rootProject.file("build/device.ec")
        val extras = rootProject.file("build/device-coverage")
        val apk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        val signature = MessageDigest.getInstance("SHA-256").digest(apk.readBytes()).joinToString("") { "%02x".format(it) }
        require(primary.isFile && extras.resolve("apk.sha256").readText() == signature) {
            "Run quality/emulator.py with --coverage for the current debug APK."
        }
        val unitTests = fileTree(layout.buildDirectory.dir("outputs")) {
            include("**/debug*/**/*.exec", "**/debug*/**/*.ec")
        }.files
        require(unitTests.any { it.extension == "exec" }) { "Run testDebugUnitTest with -Pcoverage=true first." }
        val runs = unitTests + primary + fileTree(extras) { include("*.ec") }.files
        val dir = output.get().asFile.apply { mkdirs() }
        args("report")
        args(runs)
        args("--classfiles", layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile,
            "--sourcefiles", file("src/main/java"), "--xml", dir.resolve("coverage.xml"), "--html", dir)
    }
}
