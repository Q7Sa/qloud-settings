pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") {
            name = "Fabric"
        }
        maven("https://maven.kikugie.dev/releases") {
            name = "KikuGie Releases"
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    id("dev.kikugie.stonecutter") version "0.10.1"
}

rootProject.name = "qloud-settings"

include(":core")

stonecutter {
    create(rootProject) {
        fun node(mcVersion: String, unobfuscated: Boolean) {
            version(mcVersion, mcVersion).buildscript = if (unobfuscated) {
                "build.unobf.gradle.kts"
            } else {
                "build.remap.gradle.kts"
            }
        }

        node("1.19.2", unobfuscated = false)
        node("1.20.1", unobfuscated = false)
        node("1.21.1", unobfuscated = false)
        node("1.21.11", unobfuscated = false)
        node("26.1.2", unobfuscated = true)
        node("26.2", unobfuscated = true)
        node("26.3", unobfuscated = true)

        vcsVersion = "26.3"
    }
}
