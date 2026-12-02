plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// -PphoneTestApplicationId=<id> builds a side-by-side experiment under another
// applicationId and launcher label. Code, namespace and signing stay the same.
val standardApplicationId = "com.andychen.magpie_android"
val phoneTestApplicationId = providers.gradleProperty("phoneTestApplicationId").orNull?.also { id ->
    require(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+").matches(id) && id != standardApplicationId) {
        "phoneTestApplicationId must be a package name other than $standardApplicationId"
    }
}

android {
    namespace = "com.andychen.magpie_android"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = phoneTestApplicationId ?: standardApplicationId
        manifestPlaceholders["appLabel"] =
            if (phoneTestApplicationId == null) "@string/app_name" else "@string/app_name_continuation_test"
        minSdk = 28
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.0-alpha.4"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                // The stdlib's package-private CollectionsKt hierarchy must stay together.
                packageScope = setOf("androidx.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.noise.java)
    implementation(libs.bouncycastle)
    implementation(libs.zxing.embedded)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
