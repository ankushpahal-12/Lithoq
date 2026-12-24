import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.platform.client"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "app.platform.client"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val identityBaseUrlOverride = (project.findProperty("LITHOQ_IDENTITY_BASE_URL") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val messagingBaseUrlOverride = (project.findProperty("LITHOQ_MESSAGING_BASE_URL") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val fileBaseUrlOverride = (project.findProperty("LITHOQ_FILE_BASE_URL") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val callBaseUrlOverride = (project.findProperty("LITHOQ_CALL_BASE_URL") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val spkiPinsOverride = (project.findProperty("LITHOQ_SPKI_PINS") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val manifestRsaSpkiPinsOverride = (project.findProperty("LITHOQ_MANIFEST_RSA_SPKI_PINS") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val manifestPqcSpkiPinsOverride = (project.findProperty("LITHOQ_MANIFEST_PQC_SPKI_PINS") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val frontingHostOverride = (project.findProperty("LITHOQ_FRONTING_HOST") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val bridgeUrlsOverride = (project.findProperty("LITHOQ_BRIDGE_URLS") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val playCloudProjectNumber = (project.findProperty("LITHOQ_PLAY_CLOUD_PROJECT_NUMBER") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val apkSigningCertSha256 = (project.findProperty("LITHOQ_APK_SIGNING_CERT_SHA256") as? String)
            ?.trim()
            ?.replace("\"", "")
            .orEmpty()
        val requireTrustedStoreInstall = (project.findProperty("LITHOQ_REQUIRE_TRUSTED_STORE_INSTALL") as? String)
            ?.trim()
            ?.replace("\"", "")
            ?.lowercase()
            .orEmpty()
        val explicitAppLinkHost = (project.findProperty("LITHOQ_APP_LINK_HOST") as? String)
            ?.trim()
            ?.replace("\"", "")
            ?.lowercase()
            .orEmpty()
        val derivedIdentityHost = identityBaseUrlOverride
            .takeIf { it.isNotEmpty() }
            ?.let { raw ->
                try {
                    URI(if (raw.contains("://")) raw else "https://$raw").host?.lowercase()
                } catch (_: Exception) {
                    null
                }
            }
            .orEmpty()
        val resolvedAppLinkHost = explicitAppLinkHost.ifBlank {
            derivedIdentityHost.takeIf {
                it.isNotBlank() &&
                    !it.contains("*") &&
                    it != "localhost" &&
                    it != "127.0.0.1" &&
                    it != "10.0.2.2"
            } ?: "api.lithoq.org"
        }
        require(
            resolvedAppLinkHost.isNotBlank() &&
                !resolvedAppLinkHost.contains("*") &&
                resolvedAppLinkHost != "localhost" &&
                resolvedAppLinkHost != "127.0.0.1" &&
                resolvedAppLinkHost != "10.0.2.2"
        ) {
            "LITHOQ_APP_LINK_HOST must be an explicit non-wildcard, non-localhost domain (got '$resolvedAppLinkHost')."
        }
        manifestPlaceholders["lithoqAppLinkHost"] = resolvedAppLinkHost
        resValue("string", "lithoq_app_link_host", resolvedAppLinkHost)
        resValue("string", "lithoq_identity_base_url", identityBaseUrlOverride)
        resValue("string", "lithoq_messaging_base_url", messagingBaseUrlOverride)
        resValue("string", "lithoq_file_base_url", fileBaseUrlOverride)
        resValue("string", "lithoq_call_base_url", callBaseUrlOverride)
        resValue("string", "lithoq_spki_pins", spkiPinsOverride)
        resValue("string", "lithoq_manifest_rsa_spki_pins", manifestRsaSpkiPinsOverride)
        resValue("string", "lithoq_manifest_pqc_spki_pins", manifestPqcSpkiPinsOverride)
        resValue("string", "lithoq_fronting_host", frontingHostOverride)
        resValue("string", "lithoq_bridge_urls", bridgeUrlsOverride)
        resValue("string", "lithoq_play_cloud_project_number", playCloudProjectNumber)
        resValue("string", "lithoq_apk_signing_cert_sha256", apkSigningCertSha256)
        resValue("string", "lithoq_require_trusted_store_install", requireTrustedStoreInstall)
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }
        create("preview") {
            initWith(getByName("debug"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/main/keepRules/rules.keep"
            )
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/main/keepRules/rules.keep"
            )
        }
    }
    sourceSets {
        getByName("preview") {
            java.directories.add("src/debug/java")
            kotlin.directories.add("src/debug/java")
            res.directories.add("src/debug/res")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        resValues = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    // --- Existing AndroidX & Compose Defaults ---
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.androidx.core.ktx)
    implementation("androidx.fragment:fragment-ktx:1.8.6")
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // --- 1. Post-Quantum & Classical Cryptography (Kyber-1024, ML-DSA-44, Curve25519) ---
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.80")

    // --- 2. Silicon Encrypted Database (SQLCipher 256-bit AES) ---
    implementation("net.zetetic:sqlcipher-android:4.6.1@aar")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")

    // --- 3. Hardened Network & DPoP Stack (TLS 1.3, Retrofit) ---
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.jakewharton.retrofit:retrofit2-kotlinx-serialization-converter:1.0.0")

    // --- 4. Coroutines & Serialization ---
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // --- 5. Hardware KeyStore, Play Integrity, Biometric & Google Drive AppData Auth ---
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.biometric:biometric:1.2.0-alpha05")
    implementation("com.google.android.play:integrity:1.4.0")
    implementation("com.google.android.gms:play-services-auth:21.5.1")

    // --- 6. Firebase Cloud Messaging (OS-Killed High-Priority Silent Wakeups) ---
    implementation(platform("com.google.firebase:firebase-bom:33.10.0"))
    implementation("com.google.firebase:firebase-messaging")

    // --- 7. WebRTC Media Engine (16 KB ELF-aligned + Built-in C++ FrameCryptor E2EE) ---
    implementation("io.github.webrtc-sdk:android:150.7871.09")

    // --- Testing ---
    testImplementation(libs.junit)
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}