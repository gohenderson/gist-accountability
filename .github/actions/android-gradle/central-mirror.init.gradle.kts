// CI only (installed by .github/actions/android-gradle): Google's public mirror of Maven
// Central, asked first. Maven Central rate-limits busy networks like GitHub's shared runners
// (HTTP 429), which failed builds. Google's own artifacts (Android, AndroidX) still come from
// google(), and anything the mirror lacks falls through to the project's own repositories
// (settings.gradle.kts), so nothing changes for local builds.
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"

fun org.gradle.api.artifacts.dsl.RepositoryHandler.centralMirror() {
    maven {
        name = "MavenCentralMirror"
        url = java.net.URI(mirror)
        content {
            excludeGroupByRegex("com\\.android(\\..*)?")
            excludeGroupByRegex("androidx(\\..*)?")
            excludeGroupByRegex("com\\.google\\.android(\\..*)?")
        }
    }
}

beforeSettings {
    pluginManagement.repositories.centralMirror()
    dependencyResolutionManagement.repositories.centralMirror()
}
