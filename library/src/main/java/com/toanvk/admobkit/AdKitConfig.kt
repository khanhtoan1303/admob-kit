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
 * Cấu hình khởi tạo động cho [AdMobKit], mỗi ứng dụng truyền giá trị riêng của mình vào.
 */
data class AdKitConfig(
    val defaultBannerAdUnitId: String = "",
    val defaultInterstitialAdUnitId: String = "",
    val interstitialFrequencyCapMs: Long = DEFAULT_FREQUENCY_CAP_MS,
    val maxAdContentRating: AdContentRating = AdContentRating.T,
    val ageRestrictedTreatment: AdAgeRestriction = AdAgeRestriction.UNSPECIFIED,
    val testDeviceIds: List<String> = emptyList(),
    val defaultFallbackItems: List<FallbackBannerItem> = emptyList(),
    val fallbackRotateIntervalMs: Long = DEFAULT_FALLBACK_ROTATE_MS,
    val logger: ((String) -> Unit)? = null,
) {
    companion object {
        const val DEFAULT_FREQUENCY_CAP_MS = 5 * 60 * 1000L
        const val DEFAULT_FALLBACK_ROTATE_MS = 4_000L
    }
}
