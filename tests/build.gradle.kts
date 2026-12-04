plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
    alias(libs.plugins.jetbrains.kotlin.plugin.compose)
    alias(libs.plugins.testify)
}

kotlin {
    jvmToolchain(17)
}

// Apply conditionally via CLI to avoid plugin clashes
if (project.hasProperty("library")) {
    when (project.property("library")) {
        "roborazzi" -> apply(plugin = "io.github.takahirom.roborazzi")
        "paparazzi" -> apply(plugin = "app.cash.paparazzi")
    }
}

apply(from = "custom-unit-tests.gradle.kts")
apply(from = "custom-dump-task.gradle.kts")
apply(from = "custom-paparazzi-tests.gradle.kts")
apply(from = "custom-roborazzi-tests.gradle.kts")
apply(from = "custom-testify-tests.gradle.kts")

android {
    namespace = "sergio.sastre.composable.preview.scanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "composable.preview.scanner"
        minSdk = 26
        // Needs to use any targetSdk for glance to correctly render Previews without "widthDp"
        // when using Roborazzi or instrumentation testing libs
        // Paparazzi cannot handle this
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        android.buildFeatures.buildConfig = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    lint {
        // Workaround for Lint crash: "Cannot find a KaModule for the VirtualFile"
        // Skip lintVital on release builds of this test app module
        checkReleaseBuilds = false
        // Keep CI green if other non-fatal lint checks run
        abortOnError = false
    }

    val includeScreenshotTests = project.hasProperty("includeSourceSetScreenshotTest")
    if (includeScreenshotTests) {
        sourceSets {
            getByName("androidTest") {
                java.srcDir("src/screenshotTest/java") // "src/androidTest/java")
                res.srcDir("src/screenshotTest/res")   // "src/androidTest/res")
            }
        }
    }

    buildFeatures {
        // Enables Jetpack Compose for this module
        compose = true
    }

    // Removed compileOptions and kotlinOptions as they are handled by jvmToolchain

    experimentalProperties["android.experimental.enableScreenshotTest"] = true

    @Suppress("UnstableApiUsage")
    testOptions {
        animationsDisabled = true
        managedDevices {
            val hostAbi = when (System.getProperty("os.arch")) {
                "aarch64", "arm64" -> "arm64-v8a"
                else -> "x86_64"
            }
            allDevices {
                create<com.android.build.api.dsl.ManagedVirtualDevice>("pixel3api34") {
                    device = "Pixel 3"
                    apiLevel = 34
                    systemImageSource = "aosp"
                    testedAbi = hostAbi
                }
                create<com.android.build.api.dsl.ManagedVirtualDevice>("wearoslargeapi34") {
                    device = "Wear OS Large Round"
                    apiLevel = 34
                    systemImageSource = "aosp"
                }
            }
        }
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                test.jvmArgs("-Xmx4g")
                test.testLogging { showStandardStreams = true }
                if (project.hasProperty("maxParallelForks")) {
                    test.maxParallelForks = (project.property("maxParallelForks") as String).toInt()
                }
            }
        }
    }
}

testify {
    moduleName = ":tests"
    applicationPackageId = "composable.preview.scanner"
    useTestStorage = project.hasProperty("useTestStorage")
    val isVerify = project.findProperty("verify")?.toString()?.equals("true", ignoreCase = true) ?: false
    isRecordMode = !isVerify
}

dependencies {
    implementation(project(":android"))
    implementation(project(":custompreviews"))
    implementation(project(":glance"))
    implementation(project(":wear"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.runtime)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation(libs.androidx.glance)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.preview)
    implementation(libs.androidx.glance.appwidget.preview)
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear.compose:compose-ui-tooling:1.4.0")
    implementation("androidx.wear.tiles:tiles-tooling-preview:1.6.2")
    debugImplementation("androidx.wear.tiles:tiles-tooling:1.6.2")
    implementation("androidx.wear:wear-tooling-preview:1.0.0")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-material:1.2.1")
    implementation(libs.androidx.junit.ktx)
    implementation(libs.androidx.compose.ui.test.junit4)

    screenshotTestImplementation(libs.kotlinx.collections.immutable)
    debugImplementation(libs.kotlinx.collections.immutable) {
        because("We would get NoClassFound exception when running Paparazzi and Roborazzi tests since it is used for ScreenshotImplementation")
    }

    implementation(libs.material)
    implementation(libs.androidx.core.ktx)
    implementation(libs.classgraph)

    testImplementation(libs.junit)
    testImplementation(libs.test.parameter.injector)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi)
    testImplementation(libs.robolectric)
    testImplementation(libs.paparazzi)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.test.parameter.injector)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.android.ui.testing.utils)
    androidTestImplementation(libs.androidx.navigation.compose)
    androidTestImplementation(libs.android.testify)
    androidTestImplementation(libs.testify.lib)
    androidTestUtil(libs.androidx.test.services)
}

// Provide a no-op placeholder for the lintVital task that AGP would normally create for release
// Since we disable lint on release builds (checkReleaseBuilds=false), the task is not created.
// Some CI scripts or local commands may still try to invoke :tests:lintVitalAnalyzeRelease.
// This placeholder ensures the task exists and succeeds without doing any work.
@Suppress("UnstableApiUsage")
tasks.register("lintVitalAnalyzeRelease") {
    group = "verification"
    description = "No-op placeholder. Lint vital for release is disabled in this test module."
    doLast {
        println("lintVitalAnalyzeRelease is disabled by configuration; skipping.")
    }
}

plugins.withId("io.github.takahirom.roborazzi") {
    configure<io.github.takahirom.roborazzi.RoborazziExtension> {
        outputDir.set(file("src/test/screenshots"))
    }
}

val runtimeJdkVersion = (project.findProperty("runtimeJdkVersion") as String?)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.toInt()
if (runtimeJdkVersion != null) {
    val runtimeLauncher = javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(runtimeJdkVersion))
    }
    tasks.withType<Test>().configureEach {
        javaLauncher.set(runtimeLauncher)
    }
    tasks.withType<JavaExec>().configureEach {
        javaLauncher.set(runtimeLauncher)
    }
}
