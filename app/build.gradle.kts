import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The fork's knobs come from gradle.properties (docs/forking.md); a local.properties or -P on the command line overrides.
fun knob(name: String, default: String): String = (project.findProperty(name) as String?)?.trim() ?: default
val hearthAppName = knob("hearth.appName", "Hearth")
val hearthApplicationId = knob("hearth.applicationId", "com.silverliningsllc.hearth")
val hearthDefaultBaseDomain = knob("hearth.defaultBaseDomain", "")
val hearthAccent = knob("hearth.accent", "#4a5d6e")
val hearthSourceUrl = knob("hearth.sourceUrl", "https://github.com/permittivity2/hearth-android")

android {
    namespace = "hearth.android.app"
    compileSdk = 37

    defaultConfig {
        applicationId = hearthApplicationId
        minSdk = 26
        targetSdk = 37
        versionCode = 22
        versionName = "0.20.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // the ABIs hearth-chat-core is built for (0.17.0): JNA alone would bring x86/mips/armeabi too, where chat
        // could not load its library
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }

        // The OAuth redirect: <applicationId>:/oauth2redirect (RFC 8252 private-use scheme), caught by AppAuth's receiver.
        manifestPlaceholders["appAuthRedirectScheme"] = hearthApplicationId
        resValue("string", "app_name", hearthAppName)
        buildConfigField("String", "HEARTH_APP_NAME", "\"$hearthAppName\"")
        buildConfigField("String", "HEARTH_DEFAULT_BASE_DOMAIN", "\"$hearthDefaultBaseDomain\"")
        buildConfigField("String", "HEARTH_ACCENT", "\"$hearthAccent\"")
        buildConfigField("String", "HEARTH_SOURCE_URL", "\"$hearthSourceUrl\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        resValues = true
    }
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md", "META-INF/AL2.0", "META-INF/LGPL2.1")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core:api"))
    implementation(project(":core:auth"))
    implementation(project(":core:ui"))
    implementation(project(":core:cache"))
    implementation(project(":feature:mail"))
    implementation(project(":feature:drive"))
    implementation(project(":feature:notes"))
    implementation(project(":feature:chat"))
    implementation(project(":feature:contacts"))
    implementation(project(":feature:calendar"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.appauth)
    implementation(libs.androidx.browser)
    implementation(libs.zxing.android.embedded)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.process)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.work.testing)
}
