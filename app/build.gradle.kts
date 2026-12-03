plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.ppstazio.fxplorer"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "org.ppstazio.fxplorer"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    // Dichiarata esplicitamente: arriverebbe anche da material, ma in una versione non scelta
    // da noi e priva delle API di posizione usate dall'adapter della lista.
    implementation(libs.recyclerview)
    // Trascinamento dall'alto per ricaricare la cartella.
    implementation(libs.swiperefreshlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}