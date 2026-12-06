plugins {
    id("com.android.library")
}

android {
    namespace = "com.desmond.hybridcore"
    compileSdk = 37
    defaultConfig { minSdk = 32 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Same bounded Ed25519 verifier as Cloud Core Lab, including on API 32.
    implementation("org.bouncycastle:bcprov-jdk18on:1.81")
}
