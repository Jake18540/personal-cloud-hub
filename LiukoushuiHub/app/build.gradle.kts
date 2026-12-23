import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "online.liukoushuiblog.hub"
    compileSdk = 35

    defaultConfig {
        applicationId = "online.liukoushuiblog.hub"
        minSdk = 26
        targetSdk = 35
        versionCode = 153
        versionName = "1.6.20"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val externalHubSecretsFile = File(System.getProperty("user.home"), ".android-keys/hub-secrets.properties")
        val localHubSecretsFile = rootProject.file("hub-secrets.properties")
        val hubSecrets = Properties()
        if (localHubSecretsFile.exists()) {
            hubSecrets.load(FileInputStream(localHubSecretsFile))
        } else if (externalHubSecretsFile.exists()) {
            hubSecrets.load(FileInputStream(externalHubSecretsFile))
        }
        fun secretProp(name: String): String =
            (System.getenv(name) ?: hubSecrets.getProperty(name) ?: "")
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")

        buildConfigField("String", "HUB_ACCOUNTS_SIGNING_SECRET", "\"${secretProp("HUB_ACCOUNTS_SIGNING_SECRET")}\"")
        buildConfigField("String", "DEFAULT_AI_API_KEY", "\"${secretProp("DEFAULT_AI_API_KEY")}\"")
    }

    val defaultKeyFile = File(System.getProperty("user.home"), ".android-keys/release.jks")
    val externalKeystorePropertiesFile = File(System.getProperty("user.home"), ".android-keys/keystore.properties")
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties()
    if (keystorePropertiesFile.exists()) {
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
    } else if (externalKeystorePropertiesFile.exists()) {
        keystoreProperties.load(FileInputStream(externalKeystorePropertiesFile))
    }

    signingConfigs {
        create("release") {
            val ksFilePath = System.getenv("KEYSTORE_FILE")
                ?: keystoreProperties.getProperty("storeFile")
                ?: if (defaultKeyFile.exists()) defaultKeyFile.absolutePath else "release.jks"
            storeFile = file(ksFilePath)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
                ?: keystoreProperties.getProperty("storePassword")
                ?: System.getenv("RELEASE_STORE_PASSWORD")
            keyAlias = System.getenv("KEYSTORE_ALIAS")
                ?: keystoreProperties.getProperty("keyAlias")
                ?: "liukoushui"
            keyPassword = System.getenv("KEYSTORE_KEY_PASSWORD")
                ?: keystoreProperties.getProperty("keyPassword")
                ?: System.getenv("RELEASE_KEY_PASSWORD")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/*.kotlin_module",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Compose & Material 3
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Jetpack Glance (AppWidget)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // Network & Serialization
    implementation(libs.retrofit)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.retrofit.serialization.converter)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.koog.agents.core)
    implementation(libs.koog.agents.tools)
    implementation(libs.koog.agents.event.handler)
    implementation(libs.koog.prompt.executor.openai)
    implementation(libs.koog.prompt.executor.model)
    implementation(libs.koog.prompt.llm)
    implementation(libs.koog.http.client.ktor)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Coil & Markdown
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.markdown.renderer.m3)

    // WorkManager & Biometric
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.profileinstaller)

    // Unit Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.json:json:20240303")
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
