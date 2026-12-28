import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "eu.kanade.tachiyomi.multisrc.hostlock"
    compileSdk = 36
    defaultConfig { minSdk = 21 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly("com.github.mihonapp:injekt:91edab2317")
    // JsonText/HttpRetry shared helpers (28 Dec 2026): host provides
    // OkHttp + coroutines at runtime, same compileOnly contract as
    // every extension module.
    compileOnly("com.squareup.okhttp3:okhttp:5.5.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
tasks.withType<KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
