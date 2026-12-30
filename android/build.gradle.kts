plugins {
    id("com.android.library") version "9.5.3" apply false
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}

val cargoManifest = rootProject.file("../Cargo.toml").readText()
val workspacePackage = cargoManifest.substringAfter("[workspace.package]").substringBefore("[", "")
extra["sdkVersion"] = requireNotNull(Regex("""version\s*=\s*"([^"]+)"""").find(workspacePackage)) { "Cargo workspace version is missing" }.groupValues[1]
