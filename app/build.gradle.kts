import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.parcelize)
}

// API key của Jamendo/Pixabay đọc từ local.properties (đã có sẵn trong .gitignore, không
// bao giờ lên Git) thay vì hard-code thẳng trong JamendoManager.kt/PixabayManager.kt —
// repo này là public trên GitHub, hard-code key sẽ lộ công khai cho bất kỳ ai xem code.
val secretProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(key: String) = secretProps.getProperty(key, "")

android {
    namespace = "com.example.musicalbum"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.musicalbum"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "JAMENDO_CLIENT_ID", "\"${secret("JAMENDO_CLIENT_ID")}\"")
        buildConfigField("String", "PIXABAY_API_KEY_IMAGE", "\"${secret("PIXABAY_API_KEY_IMAGE")}\"")
        buildConfigField("String", "PIXABAY_API_KEY_VIDEO", "\"${secret("PIXABAY_API_KEY_VIDEO")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }

    // Các thư viện Google Drive kéo theo grpc/guava/opencensus, vốn đóng gói chung
    // vài file META-INF trùng tên (INDEX.LIST, DEPENDENCIES, LICENSE...) — Android
    // không tự chọn được file nào nên phải khai rõ ở đây, nếu không mergeDebugJavaResource
    // sẽ báo lỗi "2 files found with path ...".
    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/ASL2.0",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

// google-http-client-android ép theo một bản guava cũ, đụng độ với gói
// listenablefuture "rỗng" mà guava bản mới tự mang theo → lỗi "Duplicate class
// com.google.common.util.concurrent.ListenableFuture". Loại module cũ này ra khỏi
// mọi configuration để chỉ còn đúng 1 nguồn cấp ListenableFuture.
configurations.all {
    exclude(group = "com.google.guava", module = "listenablefuture")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("com.github.chrisbanes:PhotoView:2.3.0")
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-ui:1.2.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Google Drive: đăng nhập + duyệt/nhập/sao lưu tệp
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.google.api-client:google-api-client-android:2.7.0") {
        exclude(group = "org.apache.httpcomponents")
    }
    implementation("com.google.apis:google-api-services-drive:v3-rev20240914-2.0.0")
    implementation("com.google.http-client:google-http-client-gson:1.44.2")
}
