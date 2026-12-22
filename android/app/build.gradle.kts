plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val licensedAssets = layout.buildDirectory.dir("generated/central-legal")
val copyProjectLicense by tasks.registering(Sync::class) {
    from(rootProject.files("../LICENSE", "../NOTICE"))
    into(licensedAssets.map { it.dir("legal") })
}
tasks.named("preBuild") { dependsOn(copyProjectLicense) }

android {
    namespace = "br.local.central"
    compileSdk = 36

    defaultConfig {
        // A fork sets its own id with -Pcentral.applicationId=org.example.central
        applicationId = providers.gradleProperty("central.applicationId").getOrElse("io.github.limaenz.centralapp")
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "0.5.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // Local performance checks use the development pairing, never the production app.
        create("optimized") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev-optimized"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    sourceSets.getByName("main").assets.srcDir(licensedAssets)

    // Libraries bring dozens of languages. The app speaks three.
    androidResources { localeFilters += listOf("en", "pt", "es") }
    packaging.resources.excludes += listOf("META-INF/androidx/**", "META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
