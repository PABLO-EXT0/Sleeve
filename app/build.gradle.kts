plugins { id("com.android.application") }

val testKey = rootProject.file("test-key.jks")

android {
    namespace = "space.vortexmc.sleeve"
    compileSdk = 37
    defaultConfig {
        applicationId = "space.vortexmc.sleeve"
        minSdk = 30
        targetSdk = 36
        versionCode = 16
        versionName = "0.11.0"
    }
    signingConfigs {
        // A throwaway key for test builds. Use a private one before a public release.
        if (testKey.exists()) create("test") {
            storeFile = testKey
            storePassword = "sleeve-test"
            keyAlias = "test"
            keyPassword = "sleeve-test"
        }
    }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    buildTypes {
        debug {
            // Lets test builds of different branches sit side by side on one phone: -Pside=.crop
            applicationIdSuffix = (project.findProperty("side") as String?) ?: ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("test")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-transformer:1.11.2")
    implementation("androidx.media3:media3-effect:1.11.2")
    implementation("com.davemorrissey.labs:subsampling-scale-image-view-androidx:3.10.0")
    // ViewPager2 brings in a very old Fragment version. This only raises it.
    constraints { implementation("androidx.fragment:fragment:1.9.2") }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.7.0")
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("robolectric.dependency.repo.id", "central-mirror")
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
    systemProperty("shots", rootProject.file("build/shots").path)
}
