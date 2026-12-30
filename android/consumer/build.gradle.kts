plugins { id("com.android.application") version "8.13.2"; id("org.jetbrains.kotlin.android") version "2.2.20" }
android {
    namespace = "dev.h82.evenrealities.consumer"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig { applicationId = "dev.h82.evenrealities.consumer"; minSdk = 26; targetSdk = 36; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
val sdkVersion = providers.gradleProperty("evenVersion").orElse("0.2.0").get()
dependencies {
    implementation("dev.h82.evenrealities:evenrealities:$sdkVersion")
    androidTestImplementation("dev.h82.evenrealities:evenrealitiestesting:$sdkVersion")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
