plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// URL base de la API. Para el emulador Android usa http://10.0.2.2:8080.
// Para un dispositivo real apuntando al backend local usa la IP de tu máquina.
// Para producción: https://api.tu-dominio.example
val pagoFacilApiBaseUrl: String =
    providers.gradleProperty("PAGO_FACIL_API_BASE_URL").orElse("http://10.0.2.2:8080").get().trimEnd('/')

android {
    namespace = "com.example.appapy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.appapy"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PAGO_FACIL_API_BASE_URL", "\"$pagoFacilApiBaseUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            storeFile = file("pago-facil-release.jks")
            storePassword = "pago-facil-storepass"
            keyAlias = "pago-facil"
            keyPassword = "pago-facil-storepass"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity:1.9.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // HTTP client — OkHttp para llamadas a la API
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JSON — Moshi para serialización/deserialización
    implementation("com.squareup.moshi:moshi-kotlin:1.15.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
