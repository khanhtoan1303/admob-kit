# AdMob Kit (`com.github.khanhtoan1303:admob-kit`)

Thư viện Compose + AdMob dùng chung cho các ứng dụng Android:
- Khởi tạo động một lần thông qua `AdKitConfig` (Ad Unit IDs, kích thước Banner `STANDARD` / `ADAPTIVE`, frequency cap, content rating, age restriction, test device IDs, logger).
- `BannerAdController` quản lý vòng đời `AdView` (`resume`, `pause`, `destroy`) gắn với Activity/Composable; hỗ trợ chia sẻ qua `LocalBannerAdController` trong app Single-Activity.
- Tách biệt nội dung phía trên (`HorizontalDivider` + padding chống bấm nhầm), giữ cố định chiều cao tránh nhảy layout.
- Skeleton shimmer khi đang tải và **Fallback Carousel** tự động xoay vòng (3–5s) khi lỗi/offline, hỗ trợ logo **PNG & SVG** (tự ẩn ảnh nếu `logo == null`, đứng yên nếu chỉ có 1 item), kèm tự retry có giới hạn.
- Quản lý Interstitial (preload theo từng Ad Unit ID không trùng request, timeout, frequency cap tính từ lúc hiển thị).

---

## 4 cách tích hợp vào dự án Android

### Cách 1: Kéo source về build trực tiếp (`includeBuild` / Git Submodule)
Đặt repo `admob-kit` cạnh project app (hoặc add làm git submodule):

1. Trong `settings.gradle.kts` của app:
```kotlin
includeBuild("../admob-kit")
```
2. Trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation("com.github.khanhtoan1303:admob-kit:1.2.1")
}
```

---

### Cách 2: Implement qua JitPack (khuyên dùng cho Public repo — không cần token)
1. Tạo release/tag trên GitHub (ví dụ `v1.2.1`).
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
    implementation("com.github.khanhtoan1303:admob-kit:v1.2.1")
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
    implementation("com.github.khanhtoan1303:admob-kit:1.2.1")
}
```

---

### Cách 4: Tải file `.aar` trực tiếp từ GitHub Actions / Releases
1. Tải `admob-kit-<version>.aar` và chép vào `app/libs/`.
2. Do file `.aar` đơn lẻ không tự kéo transitive dependencies, hãy khai báo đủ trong `app/build.gradle.kts`:
```kotlin
dependencies {
    implementation(files("libs/admob-kit-1.2.1.aar"))

    // Transitive dependencies cần thiết khi dùng .aar trực tiếp
    implementation("com.google.android.gms:play-services-ads:25.4.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.activity:activity-compose:1.13.0")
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

---

## Vòng đời, kích thước & độ bền (từ v1.1.0)

- **Banner theo vòng đời Activity:** mỗi `BannerAdController` tạo `AdView` bằng Activity context, tự `resume()` / `pause()` / `destroy()`, tự hủy khi rời composition.
  App Single-Activity có thể tạo 1 controller ở `MainActivity` rồi `CompositionLocalProvider(LocalBannerAdController provides controller)` để chuyển tab không tải lại banner:
  ```kotlin
  val controller = rememberBannerAdController(adUnitId = AdConfig.BANNER)
  CompositionLocalProvider(LocalBannerAdController provides controller) { /* UI */ }
  ```
  App nhiều Activity: chỉ cần gọi `AdBannerView(...)` ở mỗi màn, mỗi màn tự có controller riêng.
- **Kích thước:** `AdKitConfig(bannerSize = BannerSize.STANDARD)` (320×50, mặc định) hoặc `BannerSize.ADAPTIVE` (tràn ngang). Vùng banner luôn giữ chiều cao cố định để tránh nhảy layout.
- **Tự retry khi lỗi:** `bannerRetryDelayMs` (mặc định 30s, `0` = tắt) và `bannerMaxRetries` (mặc định 3). Gọi tay bằng `controller.reload()`.
- **Interstitial:** load bằng `applicationContext`, có timeout `interstitialLoadTimeoutMs` (mặc định 4s), bỏ qua nếu Activity đã đóng, quảng cáo về trễ sẽ được cache cho lần sau.
- **Quên `AdMobKit.initialize()`:** banner chuyển sang fallback thay vì Skeleton vô hạn (có log cảnh báo).
- **Lưu ý:** hai màn cùng hiện banner dùng chung 1 controller (lúc animation chuyển màn) thì màn cũ có thể trống banner trong chốc lát.

### Thay đổi so với 1.0.0 (breaking)
`AdMobKit.getSharedBannerAdView()` và `AdMobKit.bannerAdState` đã bị xóa; dùng `AdBannerView(...)` hoặc `BannerAdController`.

### Thay đổi trong v1.1.1
- `AdMobKit.initialize()` an toàn khi gọi nhiều lần / nhiều thread: SDK chỉ khởi tạo một lần, các lần sau chỉ cập nhật config; `onInitialized` luôn chạy trên main thread.
- `preloadInterstitial` / `loadAndShowInterstitial` chờ SDK khởi tạo xong mới gửi request (timeout vẫn tính từ lúc gọi).
- Preload Interstitial quản lý riêng theo từng Ad Unit ID (có thể preload nhiều ID song song).
- `AdBannerView(widthDp = ...)` mặc định đo theo chiều rộng vùng chứa thực tế qua `BoxWithConstraints`. Riêng `rememberBannerAdController(widthDp = ...)` khi gọi độc lập ở cấp Activity mặc định lấy `screenWidthDp` (truyền `widthDp` thủ công nếu dùng cho container hẹp hơn).
- `AdMobKit.markInitialized()` không còn public.

### Thay đổi trong v1.1.2
- Frequency cap Interstitial cập nhật mốc thời gian tại `onAdShowedFullScreenContent()` (thời điểm hiển thị thực tế) thay vì khi đóng quảng cáo.
- Thống nhất trạng thái request theo Ad Unit ID giữa `preloadInterstitial` và `loadAndShowInterstitial`: nếu đang preload thì `loadAndShowInterstitial` ghép chờ kết quả chung, không gửi request trùng.
- Cập nhật `README.md` đúng theo kiến trúc `BannerAdController` và phân biệt rõ `widthDp` của `AdBannerView` với `rememberBannerAdController`.

### Thay đổi trong v1.2.0
- **Khóa hiển thị Interstitial toàn cục (`isShowingInterstitial`):** đảm bảo tại một thời điểm chỉ một Interstitial hiển thị trên toàn app; request khác sẽ bỏ qua an toàn và gọi `onDismissed()` (nếu ad mới tải xong thì giữ cache cho lần sau).
- **Bật/tắt quảng cáo toàn cục (`adsEnabled` / `AdMobKit.setAdsEnabled(enabled)`):** hỗ trợ gói Remove Ads (IAP) hoặc Remote Config; khi tắt thì `AdBannerView` tự thu gọn và Interstitial bỏ qua ngay.
- **Hạn sử dụng cache Interstitial (`interstitialCacheMaxAgeMs`):** mặc định 55 phút theo khuyến nghị của AdMob.
- **Sửa các điểm edge-case:** dùng `ImageLoader` singleton cho banner fallback (tránh rò rỉ tài nguyên Coil), kiểm tra `isConfigured` ở Interstitial (tránh kẹt `inFlightUnitIds`), bọc `key(activeController)` cho `AndroidView`, đồng nhất padding `BannerSkeleton`, tự tải banner khi bật `setAdsEnabled(true)` lúc runtime, và giãn độ rộng Skeleton/Fallback tới `600.dp` khi dùng `BannerSize.ADAPTIVE`.
- **Analytics hook (`AdEventsListener`):** theo dõi `onBannerImpression`, `onBannerClicked`, `onBannerFailed`, `onInterstitialShowed`, `onInterstitialClicked`, `onInterstitialFailed`.

### Thay đổi trong v1.2.1
- Thêm `tintLogo: Boolean = false` trên `FallbackBannerItem` để tự động nhuộm màu `primary` cho các icon vector đơn sắc (trắng/đen) mà không làm biến đổi logo ảnh PNG/SVG nhiều màu.
- Nâng thời gian chuyển mặc định của Fallback Carousel (`DEFAULT_FALLBACK_ROTATE_MS`) từ `4s` lên `6s` để dễ đọc hơn.
