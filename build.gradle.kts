// Top-level build file. Plugin versions are pinned to a known-compatible stable set:
// AGP 8.5.2 <-> Gradle 8.9 <-> Kotlin 2.0.21 (with the Kotlin Compose compiler plugin).
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
