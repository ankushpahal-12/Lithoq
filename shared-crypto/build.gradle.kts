plugins {
    kotlin("multiplatform") version "2.0.21"
    id("com.android.library") version "8.7.3"
}

group = "app.platform.shared"
version = "0.1.0"

val rustIncludeDir = providers.gradleProperty("lithoq.cryptoHeaderDir")
    .map { file(it) }
    .orElse(layout.projectDirectory.dir("../../../Downloads/identity-service/crypto-core/lithoq-crypto-ffi/include"))
    .get()
    .asFile

kotlin {
    androidTarget {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
                }
            }
        }
    }

    jvm()

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
        macosArm64()
    ).forEach { appleTarget ->
        appleTarget.compilations.getByName("main") {
            cinterops.create("lithoqCrypto") {
                definitionFile.set(file("src/nativeInterop/cinterop/lithoq_crypto_core.def"))
                includeDirs(rustIncludeDir)
            }
        }
    }

    sourceSets {
        val commonMain by getting

        val jvmSharedMain by creating {
            dependsOn(commonMain)
            dependencies {
                implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
            }
        }

        val androidMain by getting {
            dependsOn(jvmSharedMain)
        }

        val jvmMain by getting {
            dependsOn(jvmSharedMain)
        }
    }
}

android {
    namespace = "app.platform.shared.crypto"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
