plugins {
    id("com.android.library")
}

android {
    namespace = "com.phlox.shttps_android_common"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            assets.srcDirs("src/main/assets", "../shttps-common/shared-assets")
        }
    }
}

dependencies {
    api(project(":shttps-server-lib"))
    api(project(":shttps-common"))
}
