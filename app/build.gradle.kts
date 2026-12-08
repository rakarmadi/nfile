import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "dev.raka.nfile"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "dev.raka.nfile"
        minSdk = 30
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.2-beta"
        // Target device is Galaxy S26: arm64 only. -Pnfile.emulator adds x86_64 (e.g. baseline profile on the emulator).
        ndk {
            abiFilters += "arm64-v8a"
            if (providers.gradleProperty("nfile.emulator").isPresent) abiFilters += "x86_64"
        }
    }

    signingConfigs {
        create("release") {
            // Credentials live in local.properties (gitignored, as is *.jks). Back up both.
            val props = Properties()
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(props::load)
            storeFile = rootProject.file(props.getProperty("nfile.keystore", "nfile-release.jks"))
            storePassword = props.getProperty("nfile.keystore.password", "")
            keyAlias = props.getProperty("nfile.key.alias", "nfile")
            keyPassword = props.getProperty("nfile.key.password", "")
        }
    }

    buildTypes {
        debug {
            ndk { abiFilters += "x86_64" } // emulator
        }
        release {
            // R8 full mode is the AGP default.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = true // Shizuku user service
    }

    // lib7zz.so is an executable; it must be extracted to nativeLibraryDir to be exec-able.
    packaging {
        jniLibs.useLegacyPackaging = true
        // Apache jars all ship these under the same path, so they cannot be packaged side by side.
        // Their content (NOTICEs + license texts) is in assets/licenses.txt, shown under Alat → Lisensi open source.
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.md",
            // AWS SDK jars duplicate graalvm native-image metadata under identical paths.
            "META-INF/native-image/**",
        )
    }
}

val build7zz = tasks.register<Exec>("build7zz") {
    val script = rootProject.file("native/build-7zz.sh")
    commandLine(script)
    inputs.file(script)
    outputs.dir("src/main/jniLibs")
}
tasks.named("preBuild") { dependsOn(build7zz) }

baselineProfile {
    dexLayoutOptimization = true
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.smbj)
    implementation(libs.jsch)
    implementation(libs.commons.net)
    implementation(libs.okhttp)
    implementation(platform(libs.aws.sdk.bom))
    implementation(libs.aws.sdk.s3) {
        // S3 transfers use the Apache HTTP client; drop the Netty async client and its META-INF clashes.
        exclude(group = "io.netty")
    }
    implementation(libs.aws.sdk.apache.client)
    implementation(libs.ftpserver)
    baselineProfile(project(":baselineprofile"))
    testImplementation(libs.junit)
}
