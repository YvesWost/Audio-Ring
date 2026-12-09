/*
 *    Copyright 2022-2024 mkckr0 <https://github.com/mkckr0>
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

@file:Suppress("UnstableApiUsage")

import java.util.Properties
import com.google.protobuf.gradle.proto

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.kotlin.plugin.parcelize)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "io.github.yveswost.audioring"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.yveswost.audioring"
        minSdk = 23
        targetSdk = 35
        versionCode = 5201
        versionName = "0.5.3"
        base.archivesName = "${rootProject.name}-$versionName"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The F-Droid build has no update channel of its own: F-Droid delivers
        // the updates. Pass -PselfUpdate=true for the GitHub release build.
        val selfUpdate = (findProperty("selfUpdate") as String?)?.toBoolean() ?: false
        buildConfigField("boolean", "SELF_UPDATE", selfUpdate.toString())
    }

    signingConfigs {
        // Debug signing uses the identity described by android-app/keystore/debug-signing.properties,
        // which is gitignored and points at a keystore kept outside the repository.
        // Without it the build falls back to the stock Android debug key.
        getByName("debug") {
            val projectDebugSigning = rootProject.file("keystore/debug-signing.properties")
            val debugSigning = Properties().apply {
                if (projectDebugSigning.exists()) projectDebugSigning.inputStream().use { load(it) }
            }
            val debugStore = debugSigning.getProperty("storeFile")?.let { rootProject.file(it) }
            if (debugStore != null && debugStore.exists()) {
                storeFile = debugStore
                storePassword = debugSigning.getProperty("storePassword")
                keyAlias = debugSigning.getProperty("keyAlias")
                keyPassword = debugSigning.getProperty("keyPassword")
                enableV3Signing = true
            }
        }
        // Release signing is optional on purpose: F-Droid builds from source on
        // its own machine, where keystore.properties does not exist, and signs
        // the APK itself. Only create the config when the file is there.
        if (rootProject.file("keystore.properties").exists()) {
            create("release") {
                val keystoreProperties = Properties().apply {
                    load(rootProject.file("keystore.properties").inputStream())
                }
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                keyAlias = keystoreProperties.getProperty("keyAlias")
                storePassword = keystoreProperties.getProperty("storePassword")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            isProfileable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    kotlin {
        jvmToolchain(17)
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            proto {
                srcDir("../../protos")
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        generateLocaleConfig = true
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.ktor.client.android)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.network)
    implementation(libs.google.protobuf.kotlin.lite)
    implementation(libs.material.kolor)
    implementation(libs.kotlinx.coroutines.guava)

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

protobuf {
    protoc {
        // The protobuf project does not publish a windows-aarch64 protoc, so
        // ARM64 Windows falls back to the x86_64 binary (runs under emulation).
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val isArm64 = System.getProperty("os.arch").lowercase().contains("aarch64")
        artifact = if (isWindows && isArm64) {
            "com.google.protobuf:protoc:${libs.versions.protobuf.get()}:windows-x86_64@exe"
        } else {
            "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java")  {
                    option("lite")
                }
            }
        }
    }
}