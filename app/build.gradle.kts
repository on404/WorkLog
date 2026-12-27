import java.util.Properties

plugins {
    id("com.android.application")
}

// Optional local signing key (keystore/ is git-ignored and never committed).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "io.github.on404.worklog"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.on404.worklog"
        minSdk = 23        // Android 6.0
        targetSdk = 37      // Android 17
        versionCode = 22
        versionName = "3.9"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Thin app: R8 removes library code and resources the app never uses
            isMinifyEnabled = true
            isShrinkResources = true
            // Signed only when a local keystore exists. CI builds it unsigned; it is signed
            // afterwards with the private key, which never goes into the repository.
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // Exactly the release build (shrunk by R8), but debug-signed so CI can install it over the
        // test app and tap through it (.github/smoke.sh): catches anything R8 might break.
        create("releaseSmoke") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        // For personal use: Android Auto shows it as a media app, which also works without Google Play
        // (src/car, CarMediaService). Never upload this one to Google Play.
        create("car") {
            initWith(getByName("release"))
            versionNameSuffix = "-car"
            matchingFallbacks += listOf("release")
        }
    }
    androidResources {
        // Only the app's own languages: drops the libraries' ~80 translations nobody sees here
        localeFilters += listOf("en", "iw", "he")
    }
    packaging {
        resources {
            // build metadata that does nothing on the phone
            excludes += listOf(
                "/META-INF/*.version", "/META-INF/**/*.kotlin_module", "/kotlin/**", "DebugProbesKt.bin"
            )
        }
    }
    dependenciesInfo {
        includeInApk = false        // Google Play still gets it in the bundle
        includeInBundle = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time on Android 6-7
        isCoreLibraryDesugaringEnabled = true
    }
    bundle {
        // The app can switch language itself (English / Hebrew): keep every language in the download
        language { enableSplit = false }
    }
    lint {
        abortOnError = false
        xmlReport = true
        htmlReport = true
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("androidx.core:core-ktx:1.19.1")          // the last one for Android 6 (1.20 needs Android 7)
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    // Only for the optional auto check-in (geofencing)
    implementation("com.google.android.gms:play-services-location:21.4.0")
    // Only for the optional Wear OS tile (idle until a watch with WorkLog says hello)
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
    // Android Auto: the screen in the car
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")
    // Installs the start-up profile (src/main/baseline-prof.txt) so the app opens faster
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    testImplementation("junit:junit:4.13.2")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-accessibility:3.7.0")
}
