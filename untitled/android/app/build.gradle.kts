plugins {
    id("com.android.application")
}

dependencies {
    implementation("androidx.core:core:1.16.0")
    implementation("androidx.webkit:webkit:1.15.0")
}

val pagoFacilApiBaseUrl = providers.gradleProperty("PAGO_FACIL_API_BASE_URL").orElse("").get().trimEnd('/')
require(pagoFacilApiBaseUrl.isEmpty() || pagoFacilApiBaseUrl.matches(Regex("https://[^\\s\"\\\\]+"))) {
    "PAGO_FACIL_API_BASE_URL debe ser una URL HTTPS válida."
}

android {
    namespace = "org.example.pagofacil"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.example.pagofacil"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "PAGO_FACIL_API_BASE_URL", "\"$pagoFacilApiBaseUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    sourceSets {
        getByName("main").assets.srcDir("../../src/main/resources")
    }
}
