plugins {
    id("java-library")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(project(":shttps-server-lib"))
    compileOnly("org.json:json:20240303")
    compileOnly("net.sf.kxml:kxml2:2.3.0")
}
