package com.toanvk.admobkit

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val STANDARD_BANNER_HEIGHT_DP = 50

/**
 * Controller quản lý tạo, tải, tạm dừng (`pause`), tiếp tục (`resume`) và hủy (`destroy`)
 * cho một [AdView] gắn với vòng đời của Activity/Composable.
 *
 * Khi được `remember` trong Compose, controller tự hủy khi rời composition (kể cả khi composition bị hủy giữa chừng).
 */
class BannerAdController(
    context: Context,
    adUnitId: String = AdMobKit.currentConfig.defaultBannerAdUnitId,
    val bannerSize: BannerSize = AdMobKit.currentConfig.bannerSize,
    widthDp: Int = 0,
) : RememberObserver {
    val resolvedAdUnitId: String = adUnitId.ifBlank { AdMobKit.currentConfig.defaultBannerAdUnitId }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _bannerAdState = MutableStateFlow(
        if (resolvedAdUnitId.isBlank()) BannerAdState.FAILED else BannerAdState.LOADING,
    )
    val bannerAdState: StateFlow<BannerAdState> = _bannerAdState.asStateFlow()

    private val kitAdSize: AdSize = resolveAdSize(context, bannerSize, widthDp)

    /** Chiều cao (dp) vùng banner cần giữ cố định để tránh nhảy layout. */
    val bannerHeightDp: Int = if (bannerSize == BannerSize.ADAPTIVE) {
        kitAdSize.height.takeIf { it > 0 } ?: STANDARD_BANNER_HEIGHT_DP
    } else {
        STANDARD_BANNER_HEIGHT_DP
    }

    private var adView: AdView? = null
    private var hasRequestedInitialLoad = false
    private var isDestroyed = false
    private var retryCount = 0

    init {
        adView = AdView(context).apply {
            setAdSize(kitAdSize)
            if (resolvedAdUnitId.isNotBlank()) {
                this.adUnitId = resolvedAdUnitId
            }
            adListener = object : AdListener() {
                override fun onAdLoaded() {
                    if (!isDestroyed) {
                        retryCount = 0
                        _bannerAdState.value = BannerAdState.LOADED
                        AdMobKit.log("Banner ad loaded ($resolvedAdUnitId).")
                    }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    if (!isDestroyed) {
                        _bannerAdState.value = BannerAdState.FAILED
                        AdMobKit.log("Banner ad failed to load ($resolvedAdUnitId): ${error.message}")
                        AdMobKit.currentConfig.eventsListener?.onBannerFailed(resolvedAdUnitId, error.code, error.message)
                        scheduleRetry()
                    }
                }

                override fun onAdImpression() {
                    if (!isDestroyed) {
                        AdMobKit.currentConfig.eventsListener?.onBannerImpression(resolvedAdUnitId)
                    }
                }

                override fun onAdClicked() {
                    if (!isDestroyed) {
                        AdMobKit.currentConfig.eventsListener?.onBannerClicked(resolvedAdUnitId)
                    }
                }
            }
        }

        when {
            resolvedAdUnitId.isBlank() -> {
                AdMobKit.log("Banner adUnitId is blank — switching to fallback state.")
            }
            !AdMobKit.isConfigured -> {
                AdMobKit.log("AdMobKit.initialize() was not called — switching to fallback state.")
                _bannerAdState.value = BannerAdState.FAILED
            }
            else -> observeAndLoadWhenReady()
        }
    }

    /** Trả về [AdView] gắn với controller này. */
    fun getAdView(): AdView? = if (isDestroyed) null else adView

    /** Yêu cầu tải lại Banner thủ công (giữ nguyên giao diện hiện tại, không nháy Skeleton). */
    fun reload() {
        if (isDestroyed || !AdMobKit.adsEnabled.value || resolvedAdUnitId.isBlank() || !AdMobKit.isInitialized.value) return
        adView?.loadAd(AdRequest.Builder().build())
    }

    fun resume() {
        if (!isDestroyed) {
            adView?.resume()
        }
    }

    fun pause() {
        if (!isDestroyed) {
            adView?.pause()
        }
    }

    /** Hủy `AdView`, hủy coroutine. Gọi nhiều lần vẫn an toàn. */
    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        scope.cancel()
        adView?.destroy()
        adView = null
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = destroy()

    override fun onAbandoned() = destroy()

    private fun scheduleRetry() {
        val cfg = AdMobKit.currentConfig
        if (!shouldRetryBanner(retryCount, cfg.bannerMaxRetries, cfg.bannerRetryDelayMs)) return
        retryCount++
        scope.launch {
            delay(cfg.bannerRetryDelayMs)
            if (!isDestroyed && _bannerAdState.value == BannerAdState.FAILED) {
                AdMobKit.log("Retrying banner load ($retryCount/${cfg.bannerMaxRetries}).")
                reload()
            }
        }
    }

    private fun observeAndLoadWhenReady() {
        if (hasRequestedInitialLoad || isDestroyed) return

        if (AdMobKit.isInitialized.value && AdMobKit.adsEnabled.value) {
            requestLoadAd()
        } else {
            AdMobKit.log("Waiting for AdMob SDK init & adsEnabled before loading banner.")
            scope.launch {
                AdMobKit.adsEnabled.first { it }
                AdMobKit.isInitialized.first { it }
                if (!isDestroyed) {
                    requestLoadAd()
                }
            }
        }
    }

    private fun requestLoadAd() {
        if (hasRequestedInitialLoad || isDestroyed) return
        hasRequestedInitialLoad = true
        _bannerAdState.value = BannerAdState.LOADING
        adView?.loadAd(AdRequest.Builder().build())
    }
}

@Suppress("DEPRECATION")
private fun resolveAdSize(context: Context, size: BannerSize, widthDp: Int): AdSize {
    if (size == BannerSize.STANDARD) return AdSize.BANNER
    val width = if (widthDp > 0) {
        widthDp
    } else {
        (context.resources.displayMetrics.run { widthPixels / density }).toInt()
    }
    return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, width) ?: AdSize.BANNER
}

/** Quyết định có nên tự tải lại Banner sau lỗi hay không (hàm thuần để dễ kiểm thử). */
internal fun shouldRetryBanner(retryCount: Int, maxRetries: Int, retryDelayMs: Long): Boolean =
    retryDelayMs > 0L && maxRetries > 0 && retryCount < maxRetries

/**
 * Cho phép chia sẻ một [BannerAdController] ở cấp Activity (ví dụ trong `MainActivity` của app Single-Activity)
 * để chuyển tab không tải lại quảng cáo nhưng vẫn gắn chặt với lifecycle của Activity đó.
 *
 * Lưu ý: một `AdView` chỉ gắn được vào một vị trí tại một thời điểm. Nếu hai màn cùng hiển thị banner
 * (ví dụ trong lúc chạy animation chuyển màn), màn cũ có thể trống banner trong thời gian ngắn.
 */
val LocalBannerAdController = staticCompositionLocalOf<BannerAdController?> { null }

/**
 * Tạo và tự động đồng bộ vòng đời (`ON_RESUME`, `ON_PAUSE`, `ON_DESTROY`) cho [BannerAdController]
 * theo `Activity` context hiện tại. Controller tự `destroy()` khi rời composition.
 *
 * [widthDp]: chiều rộng vùng banner (dp) cho [BannerSize.ADAPTIVE]; mặc định lấy theo chiều rộng màn hình.
 */
@Composable
fun rememberBannerAdController(
    adUnitId: String = AdMobKit.currentConfig.defaultBannerAdUnitId,
    bannerSize: BannerSize = AdMobKit.currentConfig.bannerSize,
    widthDp: Int? = null,
): BannerAdController {
    val activity = LocalActivity.current
    val context = activity ?: LocalContext.current
    val resolvedUnitId = adUnitId.ifBlank { AdMobKit.currentConfig.defaultBannerAdUnitId }
    val lifecycleOwner = LocalLifecycleOwner.current
    val resolvedWidthDp = widthDp ?: LocalConfiguration.current.screenWidthDp

    val controller = remember(context, resolvedUnitId, bannerSize, resolvedWidthDp) {
        BannerAdController(
            context = context,
            adUnitId = resolvedUnitId,
            bannerSize = bannerSize,
            widthDp = resolvedWidthDp,
        )
    }

    DisposableEffect(controller, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.resume()
                Lifecycle.Event.ON_PAUSE -> controller.pause()
                Lifecycle.Event.ON_DESTROY -> controller.destroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    return controller
}
