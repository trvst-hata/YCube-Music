import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)

    androidLibrary {
        namespace = "com.ytmkmp.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
        androidResources {
            enable = true
        }
        withHostTest {
            isIncludeAndroidResources = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.shadcn.compose)
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.material3)
            api(libs.compose.material.icons.extended)
            api(libs.compose.ui)
            api(libs.compose.components.resources)

            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)

            api(libs.ktor.client.core)
            api(libs.ktor.client.encoding)
            api(libs.ktor.client.content.negotiation)
            api(libs.ktor.serialization.kotlinx.json)

            api(libs.sqldelight.runtime)
            api(libs.sqldelight.coroutines)
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }

        androidMain.dependencies {
            api(libs.androidx.activity.compose)
            api(libs.androidx.webkit)
            api(libs.ktor.client.okhttp)
            api(libs.sqldelight.android.driver)
            api(libs.media3.exoplayer)
            api(libs.media3.session)
            api(libs.media3.datasource.okhttp)
            api(libs.media3.common)
            api(libs.media3.ui)
        }

        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.sqldelight.sqlite.driver)
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("ytmkmp.test.disableAudioBackend", "true")
}

sqldelight {
    databases {
        create("YtmDatabase") {
            packageName.set("com.ytmkmp.db")
            dialect("app.cash.sqldelight:sqlite-3-38-dialect:${libs.versions.sqldelight.get()}")
        }
    }
}
