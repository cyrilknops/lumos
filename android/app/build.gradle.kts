import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val localProperties =
    Properties().apply {
      val file = rootDir.resolve("local.properties")
      if (file.exists()) file.inputStream().use { load(it) }
    }

fun prop(name: String, default: String = ""): String =
    System.getenv(name.uppercase())?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty(name)?.takeIf { it.isNotBlank() }
        ?: default

// Version from the release tag (2026.12.2 → name 2026.12.2, code 20261202)
val versionNameValue = System.getenv("LUMOS_VERSION") ?: "2026.12.2"
val versionCodeValue =
    versionNameValue.split(".").let { (y, m, d) -> y.toInt() * 10000 + m.toInt() * 100 + d.toInt() }

// Image embedding model, downloaded at build time (not in git)
val modelUrl =
    "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite"
val modelFile = layout.projectDirectory.file("src/main/assets/mobilenet_v3_small.tflite")
val downloadModel by
    tasks.registering {
      outputs.file(modelFile)
      doLast {
        val f = modelFile.asFile
        if (!f.exists() || f.length() == 0L) {
          f.parentFile.mkdirs()
          uri(modelUrl).toURL().openStream().use { input -> f.outputStream().use { input.copyTo(it) } }
        }
      }
    }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(downloadModel) }

android {
  namespace = "be.knops.lumos"
  compileSdk = 36

  buildFeatures {
    buildConfig = true
    compose = true
  }

  defaultConfig {
    applicationId = "be.knops.lumos"
    minSdk = 31
    targetSdk = 36
    versionCode = versionCodeValue
    versionName = versionNameValue
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    // Developer Mode uses 0 / 0. A build for a Wearables release channel uses the project values.
    manifestPlaceholders["mwdat_application_id"] = prop("mwdat_application_id", "0")
    manifestPlaceholders["mwdat_client_token"] = prop("mwdat_client_token", "0")
  }

  signingConfigs {
    // A fixed debug key in the repo, so each CI build installs over the previous one.
    // Debug builds only; release builds use the secret keystore.
    getByName("debug") {
      storeFile = file("debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
    create("release") {
      val store = prop("lumos_keystore_file")
      if (store.isNotEmpty()) {
        storeFile = file(store)
        storePassword = prop("lumos_keystore_password")
        keyAlias = prop("lumos_key_alias", "lumos")
        keyPassword = prop("lumos_keystore_password")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      if (prop("lumos_keystore_file").isNotEmpty()) signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  androidResources { noCompress += "tflite" }
  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
  testOptions { unitTests.isReturnDefaultValues = true }
  lint { abortOnError = false }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
  implementation(project(":core"))
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.material3)
  implementation(libs.androidx.material.icons.extended)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.service)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.security.crypto)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)
  implementation(libs.mediapipe.tasks.vision)
  implementation(libs.mwdat.core)
  implementation(libs.mwdat.camera)
  implementation(libs.mwdat.inputs)
  implementation(libs.mwdat.speech)
  implementation(libs.mwdat.mockdevice)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
}
