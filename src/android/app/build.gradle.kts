import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    // Screenshot tests: ./gradlew :app:recordRoborazziDebug renders every screen (all design
    // variants, light/dark, English/German) to app/build/outputs/roborazzi; verifyRoborazziDebug
    // compares against them.
    id("io.github.takahirom.roborazzi") version "1.40.1"
}

val signingProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}

fun signingInput(propertyName: String, fileKey: String): String? =
    providers.gradleProperty(propertyName).orNull
        ?: System.getenv(propertyName)
        ?: signingProperties.getProperty(fileKey)

val releaseStorePath = signingInput("PAIRLY_ANDROID_KEYSTORE", "storeFile")
val releaseStorePassword = signingInput("PAIRLY_ANDROID_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingInput("PAIRLY_ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingInput("PAIRLY_ANDROID_KEY_PASSWORD", "keyPassword")

val edgeSdk = fileTree("libs") { include("slook*.jar", "sdk-v*.jar") }
val edgePanel = edgeSdk.any { it.name.startsWith("slook") } && edgeSdk.any { it.name.startsWith("sdk-v") }

androidComponents.onVariants { variant ->
    if (edgePanel) variant.sources.manifests.addStaticManifestFile("src/edge/AndroidManifest.xml")
}

android {
    namespace = "dev.pairly.android"
    compileSdk = 36
    // For androidx.pdf; the PDF page itself checks at runtime whether the phone has what it needs.
    compileSdkExtension = 19

    defaultConfig {
        applicationId = "dev.pairly.android"
        minSdk = 26
        targetSdk = 36
        // Release builds get both from the git tag (scripts/Build-Release.ps1); local builds are 0.0.0-dev.
        versionCode = providers.gradleProperty("PairlyVersionCode").orNull?.toIntOrNull() ?: 1
        versionName = providers.gradleProperty("PairlyVersionName").orNull ?: "0.0.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Samsung's Look SDK isn't on Maven: with its jars in libs/ (slook_v1.4.0.jar and sdk-v1.0.0.jar
    // from developer.samsung.com), Pairly gets its Edge panel (src/edge); without them it builds as before.
    defaultConfig.resValue("bool", "edge_panel", edgePanel.toString())
    if (edgePanel) sourceSets.getByName("main").java.srcDir("src/edge/java")

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    val releaseSigning = if (
        !releaseStorePath.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()
    ) {
        signingConfigs.create("privateRelease") {
            storeFile = rootProject.file(releaseStorePath)
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    } else {
        null
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            releaseSigning?.let { signingConfig = it }
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

tasks.withType<Test>().configureEach {
    // Optional Maven mirror for Robolectric's Android runtime jars (-ProbolectricRepoUrl=...), for
    // environments where Maven Central rate-limits downloads.
    providers.gradleProperty("robolectricRepoUrl").orNull?.let { systemProperty("robolectric.dependency.repo.url", it) }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

dependencies {
    if (edgePanel) implementation(edgeSdk)
    implementation(project(":streamcore"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.compose.animation:animation:1.7.8")
    implementation("androidx.compose.foundation:foundation:1.7.8")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("androidx.compose.ui:ui-tooling-preview:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling:1.7.8")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // QR scanning UI from Google Play services: no camera permission or camera code in the app.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // The scanner pulls in Fragment 1.0; Activity Result APIs need 1.3+ (release lint enforces it).
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    // The PDF page. PdfInk and PdfPageFragment use parts that may change between versions: raise it only with a test on a device.
    implementation("androidx.pdf:pdf-ink:1.0.0-beta01")
    implementation("androidx.pdf:pdf-viewer-fragment:1.0.0-beta01")
    implementation("androidx.pdf:pdf-viewer:1.0.0-beta01")
    implementation("androidx.pdf:pdf-core:1.0.0-beta01")
    implementation("com.google.android.material:material:1.13.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4:1.7.8")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.40.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.40.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.7.8")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // 3.7+ works on Android 16, where InputManager.getInstance() is gone.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.7.8")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
