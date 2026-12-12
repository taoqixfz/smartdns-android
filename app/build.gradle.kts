plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.smartdns.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.smartdns.android"
        minSdk = 28
        // 必须是 28：Android 10 起，targetSdk>=29 的应用被 SELinux 禁止执行自己数据目录里的文件
        // （W^X 策略，avc denied execute_no_trans on app_data_file）。而本应用的内核二进制是运行时
        // 解包到 files/runtime/bin 的，必须保留可执行权限。targetSdk 28 仍然可以正常安装到 Android 14+。
        targetSdk = 28
        versionCode = 11
        versionName = "1.3.7"

        // 内核更新源：CI 发布 runtime 后填自己的 manifest 地址，例如
        // https://github.com/<owner>/<repo>/releases/download/runtime-latest/manifest.json
        // 留空则只能在应用内手动填写。
        buildConfigField("String", "DEFAULT_MANIFEST_URL", "\"https://github.com/taoqixfz/smartdns-android/releases/latest/download/manifest.json\"")
    }

    signingConfigs {
        // 固定签名。CI 每次跑都是全新容器，如果沿用 AGP 自动生成的 debug keystore，
        // 每个 APK 的签名都不一样，装新版会报 INSTALL_FAILED_UPDATE_INCOMPATIBLE，
        // 只能卸载重装、配置全丢。所以把 keystore 随仓库固定下来。
        // 换掉这个 keystore = 所有已安装用户都必须卸载重装。
        create("release") {
            storeFile = rootProject.file("keystore/smartdns-release.jks")
            storePassword = "smartdns-2026"
            keyAlias = "smartdns"
            keyPassword = "smartdns-2026"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // 发布包走 R8 + 资源压缩：debug 包里带着 Compose 的 ui-tooling/Layout Inspector，
            // 光那套开发工具就占十几 MB，正式包不需要。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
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
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        }
    }

    lint {
        // targetSdk 必须停留在 28（Android 10+ 会禁止执行应用数据目录里的二进制），
        // 这不是疏忽，关掉这一条 Fatal 检查即可，其余检查照旧。
        disable += setOf("ExpiredTargetSdkVersion")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
