// The APK: the Blood cdylib that `../build.sh` puts in `build/blood`, plus the Java loader and player.
plugins { id("com.android.application") }

android {
    namespace = "app.bloodstremio.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bloodstremio.tv"
        minSdk = 28
        targetSdk = 34
        versionCode = 20
        versionName = "21-beta1"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    sourceSets["main"].apply {
        manifest.srcFile("../android/AndroidManifest.xml")
        res.srcDirs("../android/res")
        java.srcDirs("../android/java", "../common/java")
        jniLibs.srcDirs("build/blood/jniLibs")
    }
    // Releases are signed with the publisher's key; other builds with the debug key, which AGP's own
    // default may resolve elsewhere. An update installs only over an app signed with the same key.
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
            // Not debuggable: it costs about 0.5 s of cold start on the TV.
            isDebuggable = false
            signingConfig = signingConfigs.getByName(if (releaseKey.exists()) "release" else "debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
        }
    }
    packaging { jniLibs { keepDebugSymbols += "**/libbloodstremio.so" } }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("com.google.zxing:core:3.5.3")
}
