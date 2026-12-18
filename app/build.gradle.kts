plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.giber.mediasystem"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.giber.mediasystem"
        minSdk = 33
        targetSdk = 35
        versionCode = 26
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("org.jmdns:jmdns:3.6.3")
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.androidx.recyclerview)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
// Offline QR generation
dependencies {
    implementation("com.google.zxing:core:3.5.3")
}

// Certificate issuance only; platform AndroidKeyStore/JCA retains signing responsibility.
dependencies {
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
}
android {
    packaging {
        resources {
            excludes += setOf("META-INF/versions/**/OSGI-INF/MANIFEST.MF", "META-INF/INDEX.LIST")
        }
    }
}


/* GIBER - Java resource packaging */
// GIBER - Bouncy Castle license merge
android {
    packaging {
        resources {
            merges += setOf(
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
                "META-INF/LICENSE",
                "META-INF/NOTICE"
            )
        }
    }
}
