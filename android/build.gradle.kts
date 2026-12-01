// The build's own tools (the Android Gradle plugin and what it brings in). None of this is
// in the APK; the Security report checks it anyway.
buildscript {
    dependencies {
        // AGP 9 compiles Kotlin itself, with the Kotlin Gradle plugin it finds here. Its own is
        // 2.2.10, which has GHSA-r937-wjx7-w2jp (unsafe deserialization in the build cache), so
        // this asks for a newer one. :core's org.jetbrains.kotlin.jvm uses it too.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")

        // Libraries AGP brings in at versions with known vulnerabilities (Security report).
        // Raise them past the fixed version; drop a line once AGP ships a fixed one itself.
        constraints {
            classpath("com.google.guava:guava:33.8.0-jre") { because("GHSA-xxph-c9ww-hj94") }
            classpath("org.apache.commons:commons-lang3:3.22.0") { because("GHSA-j288-q9x7-2f5v") }
            classpath("org.bitbucket.b_c:jose4j:0.9.7") { because("GHSA-3677-xxcr-wjqv") }
            classpath("org.bouncycastle:bcprov-jdk18on:1.87") { because("GHSA-9pwp-9qqc-pr26, GHSA-qp49-qgx5-5m26") }
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87") { because("GHSA-wg6q-6289-32hp") }
            classpath("org.bouncycastle:bcutil-jdk18on:1.87") { because("kept with bcprov and bcpkix") }
            classpath("org.jdom:jdom2:2.0.6.1") { because("GHSA-2363-cqg2-863c") }
        }
    }
}

plugins {
    // AGP 9 compiles Kotlin itself (see the Kotlin Gradle plugin above). (Pinning one with
    // org.jetbrains.kotlin.android 2.4.21 broke once that plugin couldn't be resolved.)
    id("com.android.application") version "9.5.3" apply false
}
