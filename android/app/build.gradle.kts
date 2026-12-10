plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gyu.schedule"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gyu.schedule"
        minSdk = 24
        targetSdk = 34
        versionCode = 14
        versionName = "2.1.0"
        resourceConfigurations += listOf("zh", "en")

        // 只打包手机常用架构，控制安装包体积（ONNX Runtime 的 native 库）
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        // 用 debug 签名打包，方便直接安装体验；正式发布请换成自己的 keystore
        getByName("debug") {
            storeFile = file("keystore/debug.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
        viewBinding = false
        buildConfig = true
    }

    testOptions {
        // Robolectric 需要能读到 app 的资源（颜色、dp 换算）
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // 依赖走阿里云镜像（本机连不上 repo1.maven.org）
            it.systemProperty("robolectric.dependency.repo.id", "aliyun")
            it.systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/central")
            it.systemProperty("robolectric.offline", "false")
            it.maxHeapSize = "2g"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")
    // 课表 HTML 解析
    implementation("org.jsoup:jsoup:1.17.2")
    // 验证码识别：ONNX Runtime + ddddocr 模型（离线，端上跑）
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.17.0")

    testImplementation("junit:junit:4.13.2")
    // 界面自测：Robolectric 在电脑上跑真实的 View 测量/绘制逻辑
    testImplementation("org.robolectric:robolectric:4.11.1")
    testImplementation("androidx.test:core:1.5.0")
    testImplementation("androidx.test.ext:junit:1.1.5")
    // 单元测试里用桌面版 ONNX Runtime 跑真模型，验证端上验证码识别的预处理/解码是否正确
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.17.0")
}

// 单元测试跑在电脑上，用桌面版 onnxruntime，别把 Android 版打进测试类路径
configurations.matching { it.name.startsWith("test") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}
