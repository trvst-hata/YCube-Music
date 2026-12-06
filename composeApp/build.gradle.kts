import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.sqldelight)
}

val osName: String = System.getProperty("os.name").lowercase()
val osArch: String = System.getProperty("os.arch").lowercase()
val javafxPlatform: String = when {
    osName.contains("win") -> "win"
    osName.contains("mac") && (osArch.contains("aarch64") || osArch.contains("arm")) -> "mac-aarch64"
    osName.contains("mac") -> "mac"
    osArch.contains("aarch64") || osArch.contains("arm") -> "linux-aarch64"
    else -> "linux"
}
val javafxVersion = libs.versions.javafx.get()

kotlin {
    jvmToolchain(21)

    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.ui)
            implementation(compose.components.resources)

            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)

            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.encoding)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)

            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }

        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.sqldelight.android.driver)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.session)
            implementation(libs.media3.datasource.okhttp)
            implementation(libs.media3.common)
            implementation(libs.media3.ui)
        }

        named("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.ktor.client.cio)
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.vlcj)

            // Embedded JavaFX WebView for Google / YTMusic cookie login on Desktop
            implementation("org.openjfx:javafx-base:$javafxVersion:$javafxPlatform")
            implementation("org.openjfx:javafx-graphics:$javafxVersion:$javafxPlatform")
            implementation("org.openjfx:javafx-controls:$javafxVersion:$javafxPlatform")
            implementation("org.openjfx:javafx-media:$javafxVersion:$javafxPlatform")
            implementation("org.openjfx:javafx-web:$javafxVersion:$javafxPlatform")
            implementation("org.openjfx:javafx-swing:$javafxVersion:$javafxPlatform")
        }

        @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
        named("desktopTest").dependencies {
            implementation(compose.uiTest)
        }

        named("androidUnitTest").dependencies {
            implementation(libs.junit)
        }

        named("androidInstrumentedTest").dependencies {
            implementation("androidx.test.ext:junit:1.2.1")
            implementation("androidx.test:runner:1.6.2")
            implementation("androidx.test:core-ktx:1.6.1")
        }
    }
}

android {
    namespace = "com.ytmkmp"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.ytmkmp.player"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 33
        versionName = "1.0.27"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    splits {
        abi {
            isEnable = false
        }
    }

    signingConfigs {
        create("release") {
            val props = Properties()
            val propsFile = rootProject.file("keystore/keystore.properties")
            if (propsFile.isFile) {
                propsFile.inputStream().use { props.load(it) }
            }
            val envStoreFile = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
            val propStoreFile = props.getProperty("storeFile")?.takeIf { it.isNotBlank() }
                ?.let { rootProject.file("keystore/$it") }
            val fallbackStore = rootProject.file("keystore/ycube-release.jks")
            val resolvedStore = envStoreFile?.let { file(it) } ?: propStoreFile ?: fallbackStore

            if (resolvedStore.isFile) {
                storeFile = resolvedStore
                storePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
                    ?: props.getProperty("storePassword")
                keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
                    ?: props.getProperty("keyAlias")
                keyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
                    ?: props.getProperty("keyPassword")
            }
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    buildTypes {
        getByName("debug") {
            val relSigning = signingConfigs.getByName("release")
            if (relSigning.storeFile?.isFile == true) {
                signingConfig = relSigning
            }
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = false
            val relSigning = signingConfigs.getByName("release")
            signingConfig = if (relSigning.storeFile?.isFile == true) {
                relSigning
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

sqldelight {
    databases {
        create("YtmDatabase") {
            packageName.set("com.ytmkmp.db")
            dialect("app.cash.sqldelight:sqlite-3-38-dialect:${libs.versions.sqldelight.get()}")
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.ytmkmp.MainKt"
        jvmArgs(
            "-Dprism.order=sw",
            "-Dprism.text=t2k",
            "-Dprism.lcdtext=false",
        )

        nativeDistributions {
            targetFormats(
                TargetFormat.Exe,
                TargetFormat.Msi,
                TargetFormat.AppImage,
                TargetFormat.Deb,
            )
            packageName = "YCubeMusic"
            packageVersion = "1.0.27"
            description = "YCube Music — Standalone YouTube Music Smart Playlist & Player"
            vendor = "YCube"

            modules("java.sql", "java.naming", "jdk.jsobject", "jdk.xml.dom", "jdk.unsupported", "jdk.httpserver")

            windows {
                iconFile.set(project.file("src/desktopMain/resources/icon.ico"))
                menuGroup = "YCube Music"
                upgradeUuid = "8f4b2c19-9e77-41b0-a552-6a1f9c4e1201"
                perUserInstall = true
            }

            linux {
                iconFile.set(project.file("src/desktopMain/resources/icon.png"))
                packageName = "ycube-music"
                debMaintainer = "ycube-music@local"
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("ytmkmp.test.disableAudioBackend", "true")
    systemProperty("skiko.renderApi", "SOFTWARE")
}
