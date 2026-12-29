plugins {
    id("com.android.application") version "9.4.1"
}

// Reuse the fork's bounded, hash-verifying input stream. No generic repository,
// mirror, peer sharing or deep-link handlers are packaged in this distribution.
val verificationSources = layout.buildDirectory.dir("generated/verification/kotlin")
val importVerifier = tasks.register<Sync>("importVerifier") {
    from("../libs/download/src/androidMain/kotlin") {
        include("org/fdroid/fdroid/HashUtils.kt")
        include("org/fdroid/download/glide/AutoVerifyingInputStream.kt")
    }
    into(verificationSources)
}

android {
    namespace = "io.github.amanfucci.store"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.amanfucci.store"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }
    sourceSets.getByName("main").kotlin.directories.add(verificationSources.get().asFile.absolutePath)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
tasks.named("preBuild").configure { dependsOn(importVerifier) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
