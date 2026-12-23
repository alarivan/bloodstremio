// The APK: the Blood cdylib that `../build.sh` puts in `build/blood`, plus the Java loader and player.
plugins { id("com.android.application") }

android {
    namespace = "app.bloodstremio.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bloodstremio.tv"
        minSdk = 28
        targetSdk = 34
        versionCode = 2
        versionName = "2"
        ndk { abiFilters += "armeabi-v7a" }
    }
    sourceSets["main"].apply {
        manifest.srcFile("../android/AndroidManifest.xml")
        res.srcDirs("../android/res")
        java.srcDirs("../android/java")
        jniLibs.srcDirs("build/blood/jniLibs")
    }
    // The key the installed app was signed with; AGP's own default may resolve elsewhere.
    signingConfigs.getByName("debug").storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
    buildTypes {
        release {
            isMinifyEnabled = true
            // Not debuggable: it costs about 0.5 s of cold start on the TV.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
        }
    }
    packaging { jniLibs { keepDebugSymbols += "**/libbloodstremio.so" } }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
}
