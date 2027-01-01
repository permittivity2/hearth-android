import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// hearth-chat-core: the version and the sha256 of every file, pinned in third_party/hearth-chat-core.pin
val chatPin = Properties().apply { rootProject.file("third_party/hearth-chat-core.pin").inputStream().use { load(it) } }
val chatCoreVersion: String = chatPin.getProperty("version")
val jnaVersion: String = chatPin.getProperty("jna.version")

android {
    namespace = "hearth.android.feature.chat"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md", "META-INF/AL2.0", "META-INF/LGPL2.1")
    }
}

dependencies {
    implementation(project(":core:api"))
    implementation(project(":core:ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
    // Save to password manager: the platform's Credential Manager (no password manager = the words are copied instead)
    implementation("androidx.credentials:credentials:1.5.0")
    // the chat core (Rust, UniFFI) and the one thing it needs, both checked below
    implementation("com.silverliningsllc.hearth:hearth-chat-core:$chatCoreVersion@aar")
    implementation("net.java.dev.jna:jna:$jnaVersion@aar")
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

/**
 * The pinned bytes or no build: the core's .aar and .pom in third_party/maven (tools/fetch-chat-core.sh put them there)
 * and JNA's .aar as Gradle resolved it, each against third_party/hearth-chat-core.pin.
 */
val verifyChatCore by tasks.registering {
    description = "Checks hearth-chat-core and JNA against third_party/hearth-chat-core.pin"
    val pinFile = rootProject.file("third_party/hearth-chat-core.pin")
    val dir = rootProject.file("third_party/maven/com/silverliningsllc/hearth/hearth-chat-core/$chatCoreVersion")
    val jna = configurations.detachedConfiguration(dependencies.create("net.java.dev.jna:jna:$jnaVersion@aar"))
    inputs.file(pinFile)
    doLast {
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        for ((name, key) in listOf("hearth-chat-core-$chatCoreVersion.aar" to "aar.sha256", "hearth-chat-core-$chatCoreVersion.pom" to "pom.sha256")) {
            val f = File(dir, name)
            if (!f.isFile) throw GradleException("hearth-chat-core $chatCoreVersion is not in third_party/maven: run tools/fetch-chat-core.sh first (docs/chat.md)")
            val got = sha(f)
            if (got != chatPin.getProperty(key)) throw GradleException("$name has sha256 $got, third_party/hearth-chat-core.pin says ${chatPin.getProperty(key)}: refused")
        }
        val jnaFile = jna.singleFile
        val got = sha(jnaFile)
        if (got != chatPin.getProperty("jna.aar.sha256")) throw GradleException("${jnaFile.name} has sha256 $got, the pin says ${chatPin.getProperty("jna.aar.sha256")}: refused")
    }
}
tasks.named("preBuild") { dependsOn(verifyChatCore) }
