import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { keystoreProps.load(it) }
}

android {
    namespace = "com.ayushserver.studio"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ayushserver.studio"
        minSdk = 26
        // targetSdk 28 allows executing Termux APT-updated binaries from filesDir/usr/bin (Termux W^X model)
        targetSdk = 28
        versionCode = 37
        versionName = "1.8.2-dev13"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("full") {
            dimension = "distribution"
            buildConfigField("boolean", "IS_ULTRA_LITE", "false")
        }
        create("ultralite") {
            dimension = "distribution"
            buildConfigField("boolean", "IS_ULTRA_LITE", "true")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.setSrcDirs(emptyList<String>())
            assets.setSrcDirs(emptyList<String>())
        }
        getByName("full") {
            jniLibs.setSrcDirs(listOf("src/main/jniLibs"))
            assets.setSrcDirs(listOf("src/main/assets"))
        }
        getByName("ultralite") {
            jniLibs.setSrcDirs(emptyList<String>())
            assets.setSrcDirs(listOf("src/ultralite/assets"))
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    androidResources {
        noCompress += listOf("tgz")
    }

    lint {
        disable += listOf("ExpiredTargetSdkVersion")
    }
}

dependencies {
    implementation(project(":shttps-server-lib"))
    implementation(project(":shttps-common"))
    implementation(project(":shttps-android-common"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val syncUltraliteBundle = tasks.register<Copy>("syncUltraliteBundle") {
    from(layout.projectDirectory.file("src/main/assets/ayushserver_bundle.tgz"))
    into(layout.projectDirectory.dir("src/ultralite/assets"))
}

tasks.matching { it.name.contains("Ultralite") && it.name != "syncUltraliteBundle" }.configureEach {
    dependsOn(syncUltraliteBundle)
}
