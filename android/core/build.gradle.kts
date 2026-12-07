import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Gist's core: the app's logic in plain Kotlin, with no Android in it (models, schedules,
// scores, steps, the library, YAML backups' format, the database and Store...), so it's tested
// on the JVM in seconds, without an emulator. The app gives it its platform through small
// interfaces (Sql, Clock). The app uses it like any library. It's the first step to a
// core shared with the iPhone app (see ARCHITECTURE.md).
plugins {
    // No version: the Kotlin Gradle plugin that AGP (the root project) already brings.
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // SnakeYAML Engine (Apache-2.0), the YAML 1.2 parser/emitter for backup files.
    implementation("org.snakeyaml:snakeyaml-engine:3.2")
    // org.json: Android has its own, so the app gets that one; only the tests bring this.
    compileOnly("org.json:json:20260814")

    testImplementation("org.json:json:20260814")
    testImplementation("junit:junit:4.13.2")
    // A desktop SQLite for the database tests (the phone uses Android's).
    testImplementation("org.xerial:sqlite-jdbc:3.54.1.0")
}
