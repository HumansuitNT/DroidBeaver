import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.droidbeaver.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.droidbeaver.app"
        minSdk = 26
        targetSdk = 34
        versionCode = project.findProperty("appVersionCode")?.toString()?.toIntOrNull() ?: 20
        versionName = project.findProperty("appVersionName")?.toString() ?: "5.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = file("droidbeaver-release.jks")
            if (ksFile.exists()) {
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
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseKs = file("droidbeaver-release.jks")
            signingConfig = if (releaseKs.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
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
                "META-INF/services/java.sql.Driver"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Android-compatible JDBC 4.0 (Java 7) drivers for PostgreSQL, MySQL/MariaDB, and MS SQL Server
    implementation("org.postgresql:postgresql:42.2.27.jre7")
    implementation("mysql:mysql-connector-java:5.1.49")
    implementation("net.sourceforge.jtds:jtds:1.3.1")

    // SSH Tunneling (pure Java, Android-compatible)
    implementation("com.github.mwiede:jsch:0.2.18")

    // Biometric authentication (Fingerprint / FaceID)
    implementation("androidx.biometric:biometric:1.1.0")

    testImplementation("junit:junit:4.13.2")
}
