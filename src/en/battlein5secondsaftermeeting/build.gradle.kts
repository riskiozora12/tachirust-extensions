import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import groovy.json.JsonSlurper
import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val meta = JsonSlurper().parse(file("extension.json")) as Map<*, *>
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}

android {
    namespace = meta["pkg"] as String
    compileSdk = 36
    defaultConfig {
        applicationId = meta["pkg"] as String
        minSdk = 21
        targetSdk = 36
        versionCode = (meta["versionCode"] as Number).toInt()
        versionName = "${meta["libVersion"]}.${meta["versionCode"]}"
    }
    signingConfigs {
        create("release") {
            val store = System.getenv("SIGNING_KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile")
            if (!store.isNullOrBlank()) {
                storeFile = file(store)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
                .takeIf { it.storeFile != null } ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(project(":lib-multisrc:hostlock"))
    compileOnly(kotlin("stdlib"))
    implementation(project(":lib-multisrc:genericen"))
    compileOnly("com.github.keiyoushi:extensions-lib:42255ee5fa")
    compileOnly("com.squareup.okhttp3:okhttp:5.5.1")
    compileOnly("org.jspecify:jspecify:1.0.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    compileOnly("org.jsoup:jsoup:1.24.1")
    compileOnly("androidx.preference:preference-ktx:1.2.1")
    compileOnly("com.github.mihonapp:injekt:91edab2317")
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Icon generated at build time from icon.png (all-languages batch).
val generateIcon = tasks.register<Copy>("generateIcon") {
    from("icon.png")
    into(layout.buildDirectory.dir("generated/iconRes/mipmap-xxxhdpi"))
    rename { "ic_launcher.png" }
}
android.sourceSets.getByName("main").res.srcDir(layout.buildDirectory.dir("generated/iconRes"))
tasks.named("preBuild") { dependsOn(generateIcon) }
