plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

group = property("maven_group").toString()
version = property("mod_version").toString()

base {
    archivesName.set("${property("mod_id")}-core")
}

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val repoRoot = rootProject.projectDir.parentFile
val registryFile = File(repoRoot, "registry/options-keys.json")
val knownModsFile = File(repoRoot, "registry/known-mods.json")
val fixturesDir = File(repoRoot, "fixtures")

val generatedManifestResDir = layout.buildDirectory.dir("generated/resources/manifest")
val generateManifestKeys = tasks.register("generateManifestKeys") {
    val primaryKey = providers.gradleProperty("qloud.manifest.primaryPubKey").orElse("")
    val backupKey = providers.gradleProperty("qloud.manifest.backupPubKey").orElse("")
    inputs.property("primaryKey", primaryKey)
    inputs.property("backupKey", backupKey)
    outputs.dir(generatedManifestResDir)
    doLast {
        val outDir = generatedManifestResDir.get().file("net/q7sa/qloudsettings/core/manifest").asFile
        outDir.mkdirs()
        File(outDir, "manifest-keys.properties").writeText(
            "primary=${primaryKey.get().trim()}\nbackup=${backupKey.get().trim()}\n",
            Charsets.UTF_8
        )
    }
}

tasks.processResources {
    dependsOn(generateManifestKeys)
    from(generatedManifestResDir)
    from(registryFile) {
        into("net/q7sa/qloudsettings/core/registry")
    }
    from(knownModsFile) {
        into("net/q7sa/qloudsettings/core/registry")
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("qloud.fixtures.dir", fixturesDir.absolutePath)
    systemProperty("qloud.registry.file", registryFile.absolutePath)
    // Opt-in contract test against the real server (server/test/contract-harness.ts).
    System.getenv("QLOUD_REAL_API")?.let { systemProperty("qloud.realApi", it) }
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.register<JavaExec>("diffRegistry") {
    group = "verification"
    description = "Validates version options.txt fixtures against the key registry and diffs 1.19.2 vs 26.3."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.q7sa.qloudsettings.core.registry.RegistryDiffCli")
    val optionsDir = File(fixturesDir, "options")
    args(
        "--registry", registryFile.absolutePath,
        "--check",
        File(optionsDir, "1.19.2.txt").absolutePath,
        File(optionsDir, "1.20.1.txt").absolutePath,
        File(optionsDir, "1.21.1.txt").absolutePath,
        File(optionsDir, "1.21.11.txt").absolutePath,
        File(optionsDir, "26.1.2.txt").absolutePath,
        File(optionsDir, "26.2.txt").absolutePath,
        File(optionsDir, "26.3.txt").absolutePath,
        "--strict-unknown",
        "--compare",
        File(optionsDir, "1.19.2.txt").absolutePath,
        File(optionsDir, "26.3.txt").absolutePath
    )
}
