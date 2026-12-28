import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "eu.kanade.tachiyomi.multisrc.crotpedia"
    compileSdk = 36
    defaultConfig { minSdk = 21 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    compileOnly(project(":lib-multisrc:hostlock"))
    compileOnly(project(":lib-multisrc:zmanga"))
    compileOnly(kotlin("stdlib"))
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
