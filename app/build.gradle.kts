plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "me.mpairwelauben.food"
    compileSdk = 36

    defaultConfig {
        applicationId = "me.mpairwelauben.food"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        // 10.0.2.2 is the host machine as seen from the Android emulator. Override with -PfoodApiUrl=https://…
        val apiUrl = providers.gradleProperty("foodApiUrl").getOrElse("http://10.0.2.2:8080")
        buildConfigField("String", "API_BASE_URL", "\"$apiUrl\"")

        // The number customers call about an order. Empty hides the call button. Set with -ProstaurantPhone=+256…
        val restaurantPhone = providers.gradleProperty("restaurantPhone").getOrElse("")
        require(restaurantPhone.matches(Regex("[+0-9 ()-]*"))) { "restaurantPhone may hold only digits, spaces, +, -, ( and )" }
        buildConfigField("String", "RESTAURANT_PHONE", "\"$restaurantPhone\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // The screen tests render real layouts and strings on the JVM with Robolectric.
        unitTests.isIncludeAndroidResources = true
    }

    // MigrationTestHelper reads each exported schema from assets. Robolectric sees only the variant's assets, not the
    // test source set's, so the schemas ride in the debug APK. Release builds never include them.
    sourceSets["debug"].assets.srcDir("$projectDir/schemas")
}

kotlin {
    jvmToolchain(17)
}

ksp {
    // Exported schemas let future migrations be tested against each released version.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
