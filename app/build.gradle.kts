import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val localProperties =
    Properties().apply {
        val localPropertiesFile =
            rootProject.file("local.properties")

        if (localPropertiesFile.exists()) {
            localPropertiesFile
                .inputStream()
                .use { load(it) }
        }
    }

val keystoreProperties =
    Properties().apply {
        val keystorePropertiesFile =
            rootProject.file("keystore.properties")

        if (keystorePropertiesFile.exists()) {
            keystorePropertiesFile
                .inputStream()
                .use { load(it) }
        }
    }

val lastFmApiKey =
    (System.getenv("LASTFM_API_KEY")
        ?: localProperties.getProperty("LASTFM_API_KEY", ""))
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

val releaseStoreFilePath =
    System.getenv("GONESMART_KEYSTORE_FILE")
        ?: keystoreProperties.getProperty("storeFile")

val releaseStorePassword =
    System.getenv("GONESMART_KEYSTORE_PASSWORD")
        ?: keystoreProperties.getProperty("storePassword")

val releaseKeyAlias =
    System.getenv("GONESMART_KEY_ALIAS")
        ?: keystoreProperties.getProperty("keyAlias")

val releaseKeyPassword =
    System.getenv("GONESMART_KEY_PASSWORD")
        ?: keystoreProperties.getProperty("keyPassword")

val releaseSigningConfigured =
    !releaseStoreFilePath.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

fun gitOutput(vararg args: String): String? =
    runCatching {
        val process = ProcessBuilder(listOf("git", *args))
            .directory(rootProject.projectDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream
            .bufferedReader()
            .use { it.readText() }
            .trim()
        if (process.waitFor() == 0) output else null
    }.getOrNull()

val gitHead =
    gitOutput("rev-parse", "--short=12", "HEAD")
        ?.takeUnless(String::isBlank)
        ?: "unknown"

val gitDirty =
    gitOutput("status", "--porcelain")
        ?.isNotBlank() == true

val buildRevision =
    if (gitDirty) "$gitHead-dirty" else gitHead

android {
    namespace = "io.github.alagga.gonesmart"

    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.alagga.gonesmart"
        minSdk = 26
        targetSdk = 37
        versionCode = 50
        versionName = "0.5.1"

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField(
            "String",
            "LASTFM_API_KEY",
            "\"$lastFmApiKey\""
        )
        buildConfigField(
            "String",
            "GIT_REVISION",
            "\"$buildRevision\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            if (releaseSigningConfigured) {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }

            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility =
            JavaVersion.VERSION_11

        targetCompatibility =
            JavaVersion.VERSION_11
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation("androidx.work:work-runtime:2.10.1")
    implementation("com.google.code.gson:gson:2.13.2")
    // Keep RecyclerView aligned with the version used by the accepted GMMP
    // host runtime. Playlist ItemAnimator and Files quickNav EdgeEffectFactory
    // execute on GMMP's host-process RecyclerView implementation at runtime.
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    implementation(
        "io.github.libxposed:service:102.0.0"
    )

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")

    androidTestImplementation(
        libs.androidx.espresso.core
    )

    androidTestImplementation(
        libs.androidx.junit
    )

    compileOnly(
        "io.github.libxposed:api:102.0.0"
    )
}
