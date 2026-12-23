plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
}

val libGroup = providers.gradleProperty("group")
    .orElse(providers.environmentVariable("GROUP"))
    .orElse("com.github.khanhtoan1303")
    .get()
val libVersion = providers.gradleProperty("version")
    .orElse(providers.environmentVariable("VERSION"))
    .orElse(providers.gradleProperty("VERSION_NAME"))
    .getOrElse("1.0.0")
group = libGroup
version = libVersion

android {
    namespace = "com.toanvk.admobkit"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.google.ads)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.io.coil.compose)
    implementation(libs.io.coil.svg)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = libGroup
            artifactId = "admob-kit"
            version = libVersion

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("AdMob Kit")
                description.set("Reusable Jetpack Compose AdMob banner & interstitial manager with skeleton loading and fallback carousel.")
                url.set("https://github.com/khanhtoan1303/admob-kit")
            }
        }
    }

    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/khanhtoan1303/admob-kit")
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: findProperty("gpr.user")?.toString() ?: ""
                password = System.getenv("GITHUB_TOKEN") ?: findProperty("gpr.key")?.toString() ?: ""
            }
        }
    }
}
