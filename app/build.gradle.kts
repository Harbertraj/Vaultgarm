import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Telegram API keys from https://my.telegram.org, read from local.properties (not committed)
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.tdrive"
    compileSdk = 35
    defaultConfig { applicationId = "com.tdrive"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "0.0.1-beta"
        buildConfigField("int", "TG_API_ID", (local.getProperty("TG_API_ID") ?: "0").trim())
        buildConfigField("String", "TG_API_HASH", "\"${(local.getProperty("TG_API_HASH") ?: "").trim()}\"")
        // One-tap sign-in for Google Drive / Dropbox. Register the app once (see docs/ACCOUNT_SIGN_IN.md) and put the keys in local.properties.
        // With these set, users only see the provider's own login page and never have to type a client ID.
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${(local.getProperty("GOOGLE_CLIENT_ID") ?: "").trim()}\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"${(local.getProperty("GOOGLE_CLIENT_SECRET") ?: "").trim()}\"")
        buildConfigField("String", "DROPBOX_APP_KEY", "\"${(local.getProperty("DROPBOX_APP_KEY") ?: "").trim()}\"")
    }

    // Release signing: used only when local.properties (written by the CI workflow) points to a real keystore.
    val releaseStoreFile = local.getProperty("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = local.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = local.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = local.getProperty("RELEASE_KEY_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }
    buildTypes {
        release {
            signingConfig = if (releaseStoreFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    // One APK per ABI plus a universal APK (used for delta patches by tools/delta_release.py).
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = true } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17"; freeCompilerArgs += "-Xuse-fir-lt=false" }  // workaround: K2 light-tree AIOOBE (PsiBuilderImpl) in 2.0.x
    packaging { resources { excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST", "META-INF/*.kotlin_module", "META-INF/versions/**", "META-INF/MANIFEST.MF") } }
}
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }?.identifier ?: "universal"
            val versionName = output.versionName.get()
            (output as? com.android.build.api.variant.impl.VariantOutputImpl)?.outputFileName?.set("TDrive-$versionName-$abi-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation("com.github.tdlibx:td:1.8.56")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("commons-net:commons-net:3.11.1")
    implementation("com.github.mwiede:jsch:0.2.20")
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("org.slf4j:slf4j-nop:1.7.36")
}
