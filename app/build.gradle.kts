plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Kotlin-only compile check for CI/lint: `./gradlew -PskipNative :app:compileDebugKotlin`.
// A full APK still builds llama.cpp through CMake.
val skipNative = project.hasProperty("skipNative")

android {
    namespace = "com.privacy.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.privacy.agent"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            if (!skipNative) {
                cmake {
                    arguments += listOf(
                        "-DANDROID_STL=c++_shared",
                        // Keep llama.cpp on the pre-filesystem Android path. The app does not use
                        // dynamic GGML backends, and this avoids libc++_shared.so symbol mismatches
                        // with the PaddleOCR native libraries packaged in jniLibs.
                        "-DANDROID_PLATFORM=android-26",
                        "-DGGML_NATIVE=OFF",
                        "-DGGML_VULKAN=OFF"
                    )
                    cppFlags += "-std=c++17"
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    externalNativeBuild {
        if (!skipNative) {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            keepDebugSymbols += "**/*.so"
            pickFirsts += "lib/arm64-v8a/libc++_shared.so"
            useLegacyPackaging = true
        }
    }

    // 禁止压缩大模型文件
    androidResources {
        noCompress += listOf("onnx", "nb", "bin", "param", "onnx_data", "gguf")
    }
}

dependencies {
    // AndroidX 核心
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")

    // 协程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // 网络请求 (云端API)
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")

    // ML推理 (HaS模型 ONNX)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.16.3")

    // 加密数据库 (隐私KV存储)
    implementation("net.zetetic:android-database-sqlcipher:4.5.4")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")

    testImplementation("junit:junit:4.13.2")
}
