package com.toanvk.admobkit

/**
 * Mức độ nội dung tối đa của quảng cáo AdMob.
 */
enum class AdContentRating {
    UNSPECIFIED,
    G,
    PG,
    T,
    MA,
}

/**
 * Chế độ giới hạn độ tuổi theo chuẩn AdMob 25.x (`AgeRestrictedTreatment`).
 */
enum class AdAgeRestriction {
    UNSPECIFIED,
    TEEN,
    CHILD,
}

/**
 * Kích thước Banner: [STANDARD] = 320×50 dp cố định (gọn nhất), [ADAPTIVE] = tràn chiều ngang màn hình,
 * chiều cao do AdMob quyết định theo độ rộng (thường 50–65 dp trên điện thoại).
 */
enum class BannerSize {
    STANDARD,
    ADAPTIVE,
}

/**
 * Cấu hình khởi tạo động cho [AdMobKit], mỗi ứng dụng truyền giá trị riêng của mình vào.
 */
data class AdKitConfig(
    val bannerSize: BannerSize = BannerSize.STANDARD,
    val defaultBannerAdUnitId: String = "",
    val defaultInterstitialAdUnitId: String = "",
    val interstitialFrequencyCapMs: Long = DEFAULT_FREQUENCY_CAP_MS,
    val maxAdContentRating: AdContentRating = AdContentRating.T,
    val ageRestrictedTreatment: AdAgeRestriction = AdAgeRestriction.UNSPECIFIED,
    val testDeviceIds: List<String> = emptyList(),
    val defaultFallbackItems: List<FallbackBannerItem> = emptyList(),
    val fallbackRotateIntervalMs: Long = DEFAULT_FALLBACK_ROTATE_MS,
    /** Thời gian chờ tối đa khi tải Interstitial "nóng" (chưa preload) trước khi bỏ qua. 0 = không giới hạn. */
    val interstitialLoadTimeoutMs: Long = DEFAULT_INTERSTITIAL_TIMEOUT_MS,
    /** Khoảng chờ trước khi tự thử tải lại Banner sau lỗi. 0 = tắt tự retry. */
    val bannerRetryDelayMs: Long = DEFAULT_BANNER_RETRY_DELAY_MS,
    val bannerMaxRetries: Int = DEFAULT_BANNER_MAX_RETRIES,
    val logger: ((String) -> Unit)? = null,
) {
    companion object {
        const val DEFAULT_FREQUENCY_CAP_MS = 5 * 60 * 1000L
        const val DEFAULT_FALLBACK_ROTATE_MS = 4_000L
        const val DEFAULT_INTERSTITIAL_TIMEOUT_MS = 4_000L
        const val DEFAULT_BANNER_RETRY_DELAY_MS = 30_000L
        const val DEFAULT_BANNER_MAX_RETRIES = 3
    }
}
