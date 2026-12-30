plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
// Matrix APKs may select a host alias or a preconfigured loopback tunnel.
// No credentials, arbitrary hosts or build-time code are accepted here.
val bridgeUrl = providers.environmentVariable("EVEN_EMULATOR_WS_URL")
    .orElse("ws://10.0.2.2:47811/").get()
val bridgePort = Regex("""ws://(?:10[.]0[.]2[.]2|127[.]0[.]0[.]1):([1-9][0-9]{0,4})/""")
    .matchEntire(bridgeUrl)?.groupValues?.get(1)?.toInt()
require((bridgePort ?: 0) in 1..65535) {
    "EVEN_EMULATOR_WS_URL must be a local emulator URL with port 1–65535"
}
android {
    namespace = "dev.h82.evenrealities.example"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        buildConfigField("String", "DEFAULT_BRIDGE_URL", "\"${bridgeUrl}\"")
        applicationId = "dev.h82.evenrealities.example"; minSdk = 26; targetSdk = 36; versionCode = 1; versionName = rootProject.extra["sdkVersion"] as String; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    buildFeatures { compose = true; buildConfig = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Tests with a fixed connection share one pair of glasses, and a second app takes them from the first.
        unitTests.all { it.maxParallelForks = if (System.getenv("EVEN_EMULATOR_WS_URL").isNullOrEmpty()) System.getenv("EVEN_TEST_FORKS")?.toInt() ?: 4 else 1 }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(project(":sdk"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:runner:1.7.0")
    testImplementation("org.json:json:20240303")
    testRuntimeOnly("net.java.dev.jna:jna:5.18.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation(project(":testing"))
    androidTestImplementation(project(":testing"))
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // Compose brings an Espresso that calls an input API newer Android versions removed.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.withType<Test>().configureEach {
    val native = rootProject.file("../target/dist/android/jvm")
    inputs.dir(native).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("jna.library.path", native.absolutePath)
}
