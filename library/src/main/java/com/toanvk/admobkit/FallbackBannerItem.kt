package com.toanvk.admobkit

import androidx.annotation.DrawableRes

/**
 * Nguồn ảnh logo cho item fallback (hỗ trợ PNG, JPG, VectorDrawable và SVG).
 */
sealed interface BannerLogo {
    /** Tài nguyên drawable cục bộ trong app (PNG, WebP, Vector XML). */
    data class DrawableResId(@param:DrawableRes val resId: Int) : BannerLogo

    /** Đường dẫn ảnh từ mạng (hỗ trợ PNG, JPEG, SVG). */
    data class Url(val url: String) : BannerLogo

    /** Đường dẫn trong thư mục `assets/` của app, ví dụ `"logos/app_logo.svg"`. */
    data class Asset(val assetPath: String) : BannerLogo

    /** Dữ liệu ảnh tuỳ ý mà Coil hỗ trợ (`File`, `Uri`, `ByteArray`, ...). */
    data class Raw(val model: Any) : BannerLogo
}

/**
 * Một mục thông tin mặc định hiển thị trong vùng banner khi AdMob tải lỗi / offline.
 * - Nếu [logo] là `null`, phần ảnh sẽ được ẩn hoàn toàn để nhường chỗ cho [title] và [description].
 * - Đặt [tintLogo] = `true` khi [logo] là icon đơn sắc (VD VectorDrawable màu trắng/đen) để nhuộm theo màu `primary`.
 */
data class FallbackBannerItem(
    val title: String,
    val description: String,
    val logo: BannerLogo? = null,
    val tintLogo: Boolean = false,
)

internal fun nextCarouselIndex(currentIndex: Int, itemCount: Int): Int {
    if (itemCount <= 1) return 0
    return (currentIndex + 1) % itemCount
}

internal fun BannerLogo.toCoilModel(): Any = when (this) {
    is BannerLogo.DrawableResId -> resId
    is BannerLogo.Url -> url
    is BannerLogo.Asset -> {
        val normalized = assetPath.removePrefix("/")
        if (normalized.startsWith("file:///android_asset/")) normalized
        else "file:///android_asset/$normalized"
    }
    is BannerLogo.Raw -> model
}
