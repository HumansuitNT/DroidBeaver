import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.droidbeaver.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.droidbeaver.app"
        minSdk = 26
        targetSdk = 35
        versionCode = project.findProperty("appVersionCode")?.toString()?.toIntOrNull() ?: 60
        versionName = project.findProperty("appVersionName")?.toString() ?: "6.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "SELF_UPDATE_ENABLED", "false")
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = file("droidbeaver-release.jks")
            if (ksFile.exists() && ksFile.length() > 0L) {
                storeFile = ksFile
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                    ?: localProps.getProperty("signing.storePassword")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                    ?: localProps.getProperty("signing.keyAlias")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
                    ?: localProps.getProperty("signing.keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseKs = file("droidbeaver-release.jks")
            val isCi = System.getenv("CI")?.equals("true", ignoreCase = true) == true
            signingConfig = when {
                releaseKs.exists() && releaseKs.length() > 0L -> signingConfigs.getByName("release")
                isCi -> null // Fail closed in CI via taskGraph check below; never fall back to debug key
                else -> signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/services/java.sql.Driver",
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/**/OSGI-INF/**"
            )
        }
    }
}

gradle.taskGraph.whenReady {
    val isCi = System.getenv("CI")?.equals("true", ignoreCase = true) == true
    val releaseKs = file("droidbeaver-release.jks")
    if (isCi && (!releaseKs.exists() || releaseKs.length() == 0L)) {
        val hasReleaseTask = allTasks.any { task ->
            task.project == project &&
                task.name.contains("Release", ignoreCase = true) &&
                !task.name.contains("UnitTest", ignoreCase = true)
        }
        if (hasReleaseTask) {
            throw org.gradle.api.GradleException(
                "CI release build requires app/droidbeaver-release.jks; refusing to build unsigned or debug-signed release."
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // JDBC drivers for PostgreSQL, MySQL/MariaDB (utf8mb4 + caching_sha2_password), and MS SQL Server
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("org.mariadb.jdbc:mariadb-java-client:3.5.11")
    implementation("net.sourceforge.jtds:jtds:1.3.1")

    // SSH Tunneling (pure Java, Android-compatible) & modern algorithms provider
    implementation("com.github.mwiede:jsch:2.28.9")
    implementation("org.bouncycastle:bcprov-jdk18on:1.77")

    // Biometric authentication (Fingerprint / FaceID)
    implementation("androidx.biometric:biometric:1.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
