// The phone app: the Blood cdylib that `../build.sh` puts in `build/blood`, and the Java host
// that draws what it describes. arm64 only: every phone with Gemini Nano is.
plugins { id("com.android.application") }

android {
    namespace = "app.bloodstremio.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bloodstremio.phone"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets["main"].apply {
        manifest.srcFile("AndroidManifest.xml")
        res.srcDirs("res")
        java.srcDirs("java", "../common/java")
        jniLibs.srcDirs("build/blood/jniLibs")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // Releases are signed with the publisher's key, as the TV app is; other builds with the debug key.
    val home = System.getProperty("user.home")
    signingConfigs.getByName("debug").storeFile = file("$home/.android/debug.keystore")
    val releaseKey = file("$home/.config/bloodstremio/release.jks")
    if (releaseKey.exists()) signingConfigs.create("release") {
        storeFile = releaseKey
        storePassword = file("$home/.config/bloodstremio/release.password").readText().trim()
        keyPassword = storePassword
        keyAlias = "bloodstremio"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isDebuggable = false
            signingConfig = signingConfigs.getByName(if (releaseKey.exists()) "release" else "debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
        }
    }
    packaging { jniLibs { keepDebugSymbols += "**/libbloodstremio.so" } }
    lint { checkReleaseBuilds = false }
}

dependencies {
    // The player, as in the TV app.
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    // Google's own QR scanner screen (no camera permission) and Gemini Nano.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.mlkit:genai-prompt:1.0.0")
}
