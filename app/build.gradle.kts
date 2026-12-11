plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.codetool.app"
    compileSdk = 36
    // build-tools 34/36 的 aidl/aapt2 是 x86_64 或脚本，本机 aarch64 跑不了；
    // 37.0.0 是 aarch64 原生二进制，AIDL 编译要用它（AGP 默认挑 34.0.0）。
    // CI 的 x86_64 runner 可用 36.0.0（AGP 自己打包的 aapt2 也能跑），通过 -PCODETOOL_BUILD_TOOLS 覆盖。
    buildToolsVersion = project.findProperty("CODETOOL_BUILD_TOOLS")?.toString() ?: "37.0.0"

    defaultConfig {
        applicationId = "com.codetool.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "2.1.0"
        // 只打 arm64（tawcroot 和 rootfs 都是 aarch64）
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        // 可复用 debug/release 签名：keystore 放在仓库外层 keystore/ 目录，
        // 换环境开发用同一个签名（覆盖安装不冲突）。密码明文仅用于 debug；release 建议走环境变量/不入库。
        // 路径可用 -PCODETOOL_KEYSTORE=<路径> 覆盖（CI 从 Secret 解出 keystore 后传入相对仓库根的路径）；
        // 找不到 keystore 时回退 AGP 默认 debug 签名，构建不中断。
        val codetoolKeystorePath = project.findProperty("CODETOOL_KEYSTORE")?.toString()
            ?: "../keystore/codetool-debug.jks"
        val codetoolKeystore = rootProject.file(codetoolKeystorePath)
        if (codetoolKeystore.exists()) {
            create("codetool") {
                storeFile = codetoolKeystore
                storePassword = project.findProperty("CODETOOL_STORE_PW")?.toString() ?: "codetool-debug"
                keyAlias = project.findProperty("CODETOOL_KEY_ALIAS")?.toString() ?: "codetool-debug"
                keyPassword = project.findProperty("CODETOOL_KEY_PW")?.toString() ?: "codetool-debug"
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        debug {
            // keystore 存在时用项目统一签名；不存在（CI/新环境）用 AGP 默认 debug 签名
            if (signingConfigs.findByName("codetool") != null) {
                signingConfig = signingConfigs.getByName("codetool")
            }
        }
        release {
            isMinifyEnabled = false
            // H2：release 只在显式提供环境变量口令时签名；否则不签名（宁缺勿滥，不用调试密钥+
            // 明文回退口令签名发布包——同签名可伪造升级包绕过更新校验）。debug 仍可回退明文便于开发。
            val releasePw = project.findProperty("CODETOOL_STORE_PW")?.toString()
            val releaseAlias = project.findProperty("CODETOOL_KEY_ALIAS")?.toString()
            val releaseKeyPw = project.findProperty("CODETOOL_KEY_PW")?.toString()
            if (signingConfigs.findByName("codetool") != null &&
                !releasePw.isNullOrBlank() && !releaseAlias.isNullOrBlank() && !releaseKeyPw.isNullOrBlank()
            ) {
                signingConfig = signingConfigs.getByName("codetool")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // 不压缩 .so 和 .xz（rootfs），否则 jniLibs/assets 提取会出问题
    androidResources {
        noCompress += listOf("so", "xz")
    }

    // libtawcroot.so 是 ET_EXEC 可执行文件（伪装成 .so），必须解压到文件系统才能执行
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // sora-editor language-textmate 在 API 33 以下设备需要核心库去糖（java.time 等）
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        viewBinding = true
        // Shizuku user-service 用 AIDL 定义执行接口（IShizukuUserService.aidl）
        aidl = true
    }
}

dependencies {
    // AndroidX
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // 纯 Java XZ 解压（App 内无 xz 可执行文件，toybox tar -J 需要外部 xz）
    implementation("org.tukaani:xz:1.10")
    // Material Design（BottomNav、Toolbar 等）
    implementation("com.google.android.material:material:1.12.0")

    // sora-editor：成熟的 Android 代码编辑器（内置行号、语法高亮、大文件流畅）。
    // 替换手搓的 LineNumberEditText（行号 desync / 滑动卡顿修不干净）。
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.6")
    // language-textmate：VSCode 同款 TextMate 语法高亮（JSON grammar + 主题），
    // 给脚本/配置/skill 编辑器按文件类型提供高亮（语法文件在 assets/textmate/）。
    implementation("io.github.Rosemoe.sora-editor:language-textmate:0.23.6")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Shizuku：以 shell（adb）身份执行操作，无需 root。API v13.1.5（Maven Central）。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Termux 终端视图（源码集成，无 proot，纯终端 UI + emulator）
    implementation(project(":terminal-emulator"))
    implementation(project(":terminal-view"))

    // JVM 单元测试（不随 APK 分发）。org.json 用真实实现：
    // AGP 的 mockable android.jar 里 org.json 方法只会抛异常，测不了响应解析。
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
