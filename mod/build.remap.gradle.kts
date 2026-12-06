plugins {
    id("net.fabricmc.fabric-loom-remap")
}

val modId = project.property("mod_id").toString()
val modName = project.property("mod_name").toString()
val modVersion = project.property("mod_version").toString()
val mavenGroup = project.property("maven_group").toString()
val mcVersion = project.property("mc_version").toString()
val mcRange = project.property("mc_range").toString()
val javaVersionStr = project.property("java_version").toString()
val javaVer = javaVersionStr.toInt()
val loaderVersion = project.property("loader_version").toString()
val fabricApiVersion = project.property("fabric_api_version").toString()

group = mavenGroup
version = "$modVersion+$mcVersion"

base {
    archivesName.set(modId)
}

java {
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(javaVer)
}

dependencies {
    minecraft("com.mojang:minecraft:$mcVersion")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:$loaderVersion")
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")

    implementation(project(":core"))
    include(project(":core"))
}

tasks.processResources {
    val props = mapOf(
        "mod_id" to modId,
        "mod_name" to modName,
        "version" to project.version.toString(),
        "mc_range" to mcRange,
        "java_version" to javaVersionStr,
        "loader_version" to loaderVersion
    )
    inputs.properties(props)
    filesMatching("fabric.mod.json") {
        expand(props)
    }
}

tasks.jar {
    from(rootProject.file("../LICENSE")) {
        rename { "${it}_$modId" }
    }
}

tasks.register<Copy>("buildAndCollect") {
    group = "build"
    from(tasks.remapJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("libs"))
}
