
import com.android.build.api.variant.HostTestBuilder

plugins {
    alias(libs.plugins.android.application)
    // https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.manyu.reader"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.jmapp.reader"
        minSdk = 26
        targetSdk = 37
        versionCode = 43
        versionName = "0.25.6"
    }

    buildTypes {
        release {
            // Keep the trial APK compatible with the existing local install.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.splashscreen)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.jmcomic.android) {
        // This decoder uses Java desktop image APIs. The Android module supplies its own.
        exclude(group = "io.github.darkxanter", module = "webp-imageio")
    }
    // https://developer.android.com/training/testing/local-tests#dependencies
    testImplementation(libs.junit)
    testImplementation(libs.json.jvm)
}

// AGP 9 only creates unit tests for the tested build type by default.
androidComponents {
    beforeVariants(selector().withBuildType("release")) {
        it.hostTests.getValue(HostTestBuilder.UNIT_TEST_TYPE).enable = true
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn("testReleaseUnitTest")
}
