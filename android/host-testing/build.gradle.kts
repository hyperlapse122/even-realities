plugins { id("org.jetbrains.kotlin.jvm"); id("maven-publish") }
kotlin { jvmToolchain(17) }
java { withSourcesJar() }
sourceSets["main"].java.srcDir("../../target/dist/host/kotlin")
dependencies { implementation("net.java.dev.jna:jna:5.19.1"); testImplementation("junit:junit:4.13.2") }
publishing { publications { create<MavenPublication>("release") {
    from(components["java"])
    groupId = "dev.h82.evenrealities"
    artifactId = "evenrealitieshosttesting"
    version = rootProject.extra["sdkVersion"] as String
} }; repositories { maven { url = uri(rootProject.layout.projectDirectory.dir("sdk/build/repo")) } } }
tasks.test {
    systemProperty("jna.library.path", rootProject.file("../target/dist/host").absolutePath)
    testLogging { events("passed", "failed", "skipped") }
}
tasks.processResources {
    from(rootProject.file("../target/dist/host/libeven_testing.dylib")) { into("darwin-aarch64") }
    from(rootProject.file("../target/dist/host/libeven_testing.dylib")) { into("darwin-x86-64") }
}
