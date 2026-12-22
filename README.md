# AdMob Kit (`com.github.khanhtoan1303:admob-kit`)

Thư viện Compose + AdMob dùng chung cho các ứng dụng Android:
- Khởi tạo động thông qua `AdKitConfig` (Ad Unit IDs, frequency cap, content rating, age restriction, test device IDs, logger).
- `AdBannerView` dùng chung 1 `AdView` singleton (`320×50 BANNER`) tránh nháy/tải lại khi chuyển tab.
- Tách biệt nội dung phía trên (`HorizontalDivider` + padding chống bấm nhầm), giữ cố định chiều cao `50.dp` tránh nhảy layout.
- Skeleton shimmer khi đang tải và **Fallback Carousel** tự động xoay vòng (3–5s) khi lỗi/offline, hỗ trợ logo **PNG & SVG** (tự ẩn ảnh nếu `logo == null`, đứng yên nếu chỉ có 1 item).
- Quản lý Interstitial (preload + frequency cap).

---

## 3 cách tích hợp vào dự án Android

### Cách 1: Kéo source về build trực tiếp (`includeBuild` / Git Submodule)
Đặt repo `admob-kit` cạnh project app (hoặc add làm git submodule):

1. Trong `settings.gradle.kts` của app:
```kotlin
includeBuild("../admob-kit")
```
2. Trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation("com.github.khanhtoan1303:admob-kit:1.0.0")
}
```

---

### Cách 2: Implement qua JitPack (khuyên dùng cho Public repo — không cần token)
1. Tạo release/tag trên GitHub (ví dụ `v1.0.0` hoặc `1.0.0`).
2. Trong `settings.gradle.kts` của app:
```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```
3. Trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation("com.github.khanhtoan1303:admob-kit:v1.0.0")
}
```

---

### Cách 3: Implement qua Maven (GitHub Packages)
Khi merge vào `master`, GitHub Actions tự động publish package kèm đầy đủ transitive dependencies (`.pom`). Lưu ý GitHub Packages luôn yêu cầu token `read:packages`.

1. Trong `settings.gradle.kts` của app:
```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/khanhtoan1303/admob-kit")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
                password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
            }
        }
    }
}
```
2. Trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation("com.github.khanhtoan1303:admob-kit:1.0.0")
}
```

---

### Cách 4: Tải file `.aar` trực tiếp từ GitHub Actions / Releases
1. Tải `admob-kit-<version>.aar` và chép vào `app/libs/`.
2. Do file `.aar` đơn lẻ không tự kéo transitive dependencies, hãy khai báo đủ trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation(files("libs/admob-kit-1.0.0.aar"))

    // Transitive dependencies cần thiết khi dùng .aar trực tiếp
    implementation("com.google.android.gms:play-services-ads:25.4.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.compose.material3:material3")
}
```

---

## Sử dụng nhanh

### 1. Khởi tạo trong `Application`
```kotlin
AdMobKit.initialize(
    context = this,
    config = AdKitConfig(
        defaultBannerAdUnitId = "ca-app-pub-xxx/banner",
        defaultInterstitialAdUnitId = "ca-app-pub-xxx/interstitial",
        interstitialFrequencyCapMs = 5 * 60 * 1000L,
        maxAdContentRating = AdContentRating.T,
        ageRestrictedTreatment = AdAgeRestriction.UNSPECIFIED,
        defaultFallbackItems = listOf(
            FallbackBannerItem(
                title = "Mẹo học nhanh",
                description = "Ôn lại các câu hay sai mỗi ngày 10 phút.",
                logo = BannerLogo.DrawableResId(R.drawable.ic_tip), // hoặc BannerLogo.Url / Asset (hỗ trợ PNG & SVG)
            ),
            FallbackBannerItem(
                title = "Học mọi lúc",
                description = "Ứng dụng hoạt động mượt mà ngay cả khi ngoại tuyến.",
                logo = null, // tự ẩn khung ảnh, chỉ hiện title & description
            ),
        ),
        fallbackRotateIntervalMs = 4_000L, // tự đổi sau mỗi 4s (tối thiểu 3s)
        logger = { message -> Timber.tag("AdMobKit").d(message) },
    ),
)
```

### 2. Hiển thị Banner trong Compose
```kotlin
AdBannerView(
    adUnitId = AdConfig.BANNER_LEARNING, // hoặc bỏ trống để dùng defaultBannerAdUnitId
)
```

### 3. Preload & Show Interstitial
```kotlin
AdMobKit.preloadInterstitial(activity)

AdMobKit.loadAndShowInterstitial(activity) {
    // Callback chạy sau khi đóng quảng cáo hoặc bỏ qua do frequency cap / lỗi
}
```
