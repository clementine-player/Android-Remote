import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.protobuf)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: CI passes the keystore via environment variables; locally a
// key.properties file (see key.properties.sample) can be used instead.
val keyProperties = Properties().apply {
    val file = file("key.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env) ?: keyProperties.getProperty(prop)

// The Android runtimes the unit tests run on in Robolectric: one for each SDK the tests ask for
// (robolectric.properties, and @Config). Gradle downloads them, so they're in its cache, which
// CI keeps; Robolectric then runs offline from this copy rather than fetching them from Maven
// Central itself on every run, which it rate-limits.
val robolectricRuntimes = listOf(
    libs.robolectric.sdk28,
    libs.robolectric.sdk30,
    libs.robolectric.sdk36,
).map { runtime ->
    // A configuration each: they're versions of one module, of which a configuration keeps
    // only the newest.
    configurations.detachedConfiguration(dependencies.create(runtime.get())).apply {
        isTransitive = false
    }
}
val robolectricRuntimesDir = layout.buildDirectory.dir("robolectric-runtimes")
val syncRobolectricRuntimes by tasks.registering(Sync::class) {
    from(robolectricRuntimes)
    into(robolectricRuntimesDir)
}

android {
    // Bouncy Castle's jars each carry their own multi-release metadata and licence files.
    packaging {
        resources {
            excludes += setOf("META-INF/versions/**", "META-INF/LICENSE.md", "META-INF/BCRSA204.*")
        }
    }
    namespace = "de.qspool.clementineremote"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.qspool.clementineremote"
        minSdk = 23
        targetSdk = 37
        // master keeps the next version with -dev. Each release commit sets both (see
        // .github/workflows/release.yml), and F-Droid reads them from its tag.
        versionCode = 800
        versionName = "13-dev"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The builds differ only in their application ID. Google Play reserves
    // de.qspool.clementineremote for the original author's account, so the Play build has its
    // own; F-Droid and GitHub Releases keep the original, so existing installs upgrade.
    flavorDimensions += "store"
    productFlavors {
        create("fdroid") {
            dimension = "store"
            isDefault = true
        }
        create("play") {
            dimension = "store"
            applicationId = "org.clementine_player.remote"
        }
    }

    signingConfigs {
        create("release") {
            signingValue("SIGNING_KEYSTORE", "keystore")?.let { storeFile = file(it) }
            storePassword = signingValue("SIGNING_KEYSTORE_PASSWORD", "keystore.password")
            keyAlias = signingValue("SIGNING_KEY_ALIAS", "key.alias")
            keyPassword = signingValue("SIGNING_KEY_PASSWORD", "key.password")
        }
    }

    // Features still being built are on in debug builds, and in development builds when CI passes
    // -PtestingFeatures=true (see .github/workflows/dev.yml), but never in releases.
    val testingFeatures = project.findProperty("testingFeatures")?.toString() == "true"

    buildTypes {
        debug {
            buildConfigField("boolean", "TESTING_FEATURES", "true")
            // For the manifest: parts only features still being built need are disabled without them.
            resValue("bool", "testing_features", "true")
        }
        release {
            buildConfigField("boolean", "TESTING_FEATURES", testingFeatures.toString())
            resValue("bool", "testing_features", testingFeatures.toString())
            // F-Droid removes the signingConfigs block before building, and signs with its own key.
            signingConfigs.findByName("release")?.takeIf { it.storeFile != null }?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.dependsOn(syncRobolectricRuntimes)
            test.systemProperty("robolectric.offline", "true")
            test.systemProperty(
                "robolectric.dependency.dir",
                robolectricRuntimesDir.get().asFile.absolutePath
            )
            // Robolectric's Android 36 runtime reaches into JDK internals.
            test.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED")
            // Every test runs in one JVM, whose default 512 MB heap ran out decoding a drawable
            // once the suite passed about 620 Robolectric tests.
            test.maxHeapSize = "2g"
            test.testLogging {
                events("failed")
                exceptionFormat = TestExceptionFormat.FULL
            }
            // Integration tests against a real Clementine (see clementine-it/) run only
            // when a host is given: ./gradlew testFdroidDebugUnitTest -Pclementine.host=localhost
            val host = project.findProperty("clementine.host") as String?
            if (host == null) {
                test.exclude("**/integration/**")
            } else {
                test.systemProperty("clementine.host", host)
                listOf("clementine.port", "clementine.authCode").forEach { name ->
                    project.findProperty(name)?.let { test.systemProperty(name, it) }
                }
                test.outputs.upToDateWhen { false }
            }
        }
    }

    lint {
        disable += "MissingQuantity"
        // Existing issues are recorded in the baseline; CI fails on new ones.
        baseline = file("lint-baseline.xml")
    }
}

base {
    archivesName.set("ClementineRemote")
}

// Development builds and releases take their version from CI, which passes it in: every build
// uploaded needs a higher version code than the last (see .github/workflows/dev.yml and
// release.yml). The versions above are master's and, in a release commit, F-Droid's.
androidComponents {
    onVariants { variant ->
        val code = project.findProperty("versionCodeOverride")?.toString()?.toInt()
        val name = project.findProperty("versionNameOverride")?.toString()
        variant.outputs.forEach { output ->
            code?.let { output.versionCode.set(it) }
            name?.let { output.versionName.set(it) }
        }
    }
}

protobuf {
    protoc {
        artifact = libs.protoc.get().toString()
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") { option("lite") }
            }
        }
    }
}

// UnifiedPush decrypts pushes with Tink, and asks for its build for servers, which brings the full
// protobuf library. That has the same classes as the lite one here. The Android build has its own
// copy inside, under other names.
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.google.crypto.tink:tink"))
            .using(module(libs.tink.android.get().toString()))
            .because("the server build of Tink clashes with protobuf-javalite")
    }
}

dependencies {
    implementation(libs.media3.session)
    // Plays what Clementine streams, when this phone is its speaker.
    implementation(libs.media3.exoplayer)
    implementation(libs.protobuf.javalite)
    // TLS 1.3 with an external pre-shared key, which Android's own TLS can't do, for the encrypted
    // connection to Clementine.
    implementation(libs.bouncycastle.tls)
    // The camera and a QR code reader, to scan Clementine's pairing code.
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.cpp)
    // Pushes from Clementine, which wake the phone for changes to what's kept on it. They come
    // through a UnifiedPush app if there's one on the phone, and otherwise, only in the Google Play
    // build, through Google's service.
    implementation(libs.unifiedpush.connector)
    "playImplementation"(libs.unifiedpush.fcm)
    constraints {
        // Nothing here uses fragments, but camera-view depends on a 2019 release of them, which
        // Google Play reports as outdated. Ask for a current one instead.
        implementation(libs.androidx.fragment) {
            because("camera-view asks for fragment 1.1.0, which Google Play flags as outdated")
        }
    }

    // The UI moves to Jetpack Compose one screen at a time (see the plan's Phase 5).
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    // The home-screen widget.
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    // Glance brings WorkManager 2.7.1, and with it Room 2.2.5, whose R8 rule keeps the name of
    // WorkManager's database but not the constructor Room makes it with, so release builds
    // crashed at launch. Newer WorkManager brings a Room whose rule keeps it.
    implementation(libs.androidx.work.runtime)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(composeBom)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.glance.appwidget.testing)
    androidTestImplementation(composeBom)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    implementation(libs.jmdns)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // Compose's test library brings Espresso 3.5, whose ViewActions reflect on
    // InputManager.getInstance(), which Android 17 removed: every Compose test fails with
    // NoSuchMethodException. 3.7 uses the public API.
    androidTestImplementation(libs.androidx.test.espresso.core)
}

// Name each use of a deprecated Java API, as Kotlin's compiler does, rather than a note that some
// file uses one.
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Xlint:deprecation")
}
