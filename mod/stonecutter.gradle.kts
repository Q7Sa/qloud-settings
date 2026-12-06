plugins {
    id("dev.kikugie.stonecutter")
    id("net.fabricmc.fabric-loom-remap") version "1.19.7" apply false
    id("net.fabricmc.fabric-loom") version "1.19.7" apply false
}

stonecutter active "26.3" /* [SC] DO NOT EDIT */

stonecutter.tasks {
    order("buildAndCollect")
}

tasks.register("chiseledBuild") {
    group = "project"
    dependsOn(stonecutter.tasks.names("buildAndCollect").map { it.values })
}
