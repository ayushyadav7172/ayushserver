plugins {
    id("java-library")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api("com.guardsquare:proguard-annotations:7.6.1")
    api("org.jetbrains:annotations:26.0.1")
}
