package com.toanvk.admobkit

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AgeRestrictedTreatment
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Singleton quản lý cấu hình động, khởi tạo AdMob SDK và Interstitial Ad.
 * Banner AdView được quản lý theo vòng đời Activity/Composable thông qua [BannerAdController].
 */
object AdMobKit {

    @Volatile
    private var config = AdKitConfig()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /** `true` sau khi [initialize] được gọi; dùng để phát hiện quên cấu hình trong Application. */
    @Volatile
    var isConfigured: Boolean = false
        private set

    private var lastInterstitialShownTime = 0L
    private var preloadedInterstitial: InterstitialAd? = null
    private var preloadedAdUnitId: String? = null
    private var isPreloading = false

    val currentConfig: AdKitConfig
        get() = config

    /**
     * Cập nhật cấu hình động và khởi chạy AdMob SDK bất đồng bộ.
     * Gọi một lần trong `Application.onCreate()`.
     */
    fun initialize(
        context: Context,
        config: AdKitConfig,
        onInitialized: (() -> Unit)? = null,
    ) {
        this.config = config
        isConfigured = true
        applyRequestConfiguration(config)

        val appContext = context.applicationContext
        initScope.launch {
            MobileAds.initialize(appContext) { status ->
                log("AdMob initialized: ${status.adapterStatusMap}")
                markInitialized()
                onInitialized?.invoke()
            }
        }
    }

    /**
     * Cập nhật cấu hình động mà không khởi chạy lại `MobileAds.initialize()`.
     */
    fun updateConfig(config: AdKitConfig) {
        this.config = config
        applyRequestConfiguration(config)
    }

    /**
     * Đánh dấu SDK đã khởi tạo xong để các [BannerAdController] đang chờ bắt đầu tải quảng cáo.
     */
    fun markInitialized() {
        mainHandler.post {
            _isInitialized.value = true
        }
    }

    /** Preload Interstitial để hiển thị nhanh khi chuyển màn hình. */
    fun preloadInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
    ) {
        if (!activity.isUsableForAds()) return

        val resolvedUnitId = adUnitId.ifBlank { config.defaultInterstitialAdUnitId }
        if (resolvedUnitId.isBlank()) return
        if (isPreloading || (preloadedInterstitial != null && preloadedAdUnitId == resolvedUnitId)) return

        isPreloading = true
        InterstitialAd.load(
            activity.applicationContext,
            resolvedUnitId,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    log("Interstitial preloaded.")
                    preloadedInterstitial = ad
                    preloadedAdUnitId = resolvedUnitId
                    isPreloading = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    log("Interstitial preload failed: ${error.message}")
                    preloadedInterstitial = null
                    preloadedAdUnitId = null
                    isPreloading = false
                }
            },
        )
    }

    /**
     * Hiển thị Interstitial (ưu tiên bản đã preload) kèm kiểm soát frequency cap và trạng thái [Activity].
     * [onDismissed] luôn được gọi sau khi đóng quảng cáo, bỏ qua hoặc lỗi.
     */
    fun loadAndShowInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
        onDismissed: () -> Unit,
    ) {
        if (!activity.isUsableForAds()) {
            onDismissed()
            return
        }

        val resolvedUnitId = adUnitId.ifBlank { config.defaultInterstitialAdUnitId }
        if (resolvedUnitId.isBlank()) {
            onDismissed()
            return
        }

        if (shouldSkipByFrequencyCap(lastInterstitialShownTime, System.currentTimeMillis(), config.interstitialFrequencyCapMs)) {
            log("Interstitial skipped — frequency cap.")
            onDismissed()
            return
        }

        val ad = preloadedInterstitial?.takeIf { preloadedAdUnitId == resolvedUnitId }
        if (ad != null) {
            log("Showing preloaded interstitial.")
            preloadedInterstitial = null
            preloadedAdUnitId = null
            ad.fullScreenContentCallback = buildCallback(onDismissed)
            ad.show(activity)
            return
        }

        log("No preloaded interstitial — loading dynamically.")
        val finished = AtomicBoolean(false)
        val finishOnce: () -> Unit = {
            if (finished.compareAndSet(false, true)) onDismissed()
        }
        val timeoutMs = config.interstitialLoadTimeoutMs
        val timeoutRunnable = Runnable {
            if (finished.compareAndSet(false, true)) {
                log("Interstitial load timed out — skipping.")
                onDismissed()
            }
        }
        if (timeoutMs > 0L) mainHandler.postDelayed(timeoutRunnable, timeoutMs)

        InterstitialAd.load(
            activity.applicationContext,
            resolvedUnitId,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(interstitialAd: InterstitialAd) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    if (finished.get() || !activity.isUsableForAds()) {
                        // Đã quá hạn hoặc Activity đã đóng: giữ lại để dùng lần sau thay vì hiển thị trễ
                        log("Interstitial loaded late/after activity finished — caching for later.")
                        preloadedInterstitial = interstitialAd
                        preloadedAdUnitId = resolvedUnitId
                        finishOnce()
                        return
                    }
                    log("Interstitial loaded dynamically.")
                    finished.set(true)
                    interstitialAd.fullScreenContentCallback = buildCallback(onDismissed)
                    interstitialAd.show(activity)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    log("Interstitial load failed: ${error.message}")
                    finishOnce()
                }
            },
        )
    }

    internal fun log(message: String) {
        config.logger?.invoke(message)
    }

    private fun applyRequestConfiguration(cfg: AdKitConfig) {
        val builder = MobileAds.getRequestConfiguration().toBuilder()
            .setAgeRestrictedTreatment(cfg.ageRestrictedTreatment.toSdkValue())
            .setMaxAdContentRating(cfg.maxAdContentRating.toSdkValue())

        if (cfg.testDeviceIds.isNotEmpty()) {
            builder.setTestDeviceIds(cfg.testDeviceIds)
        }
        MobileAds.setRequestConfiguration(builder.build())
    }

    private fun buildCallback(onDismissed: () -> Unit) = object : FullScreenContentCallback() {
        override fun onAdDismissedFullScreenContent() {
            log("Interstitial dismissed.")
            lastInterstitialShownTime = System.currentTimeMillis()
            onDismissed()
        }

        override fun onAdFailedToShowFullScreenContent(error: AdError) {
            log("Interstitial failed to show: ${error.message}")
            onDismissed()
        }

        override fun onAdShowedFullScreenContent() {
            log("Interstitial showed fullscreen.")
        }
    }
}

private fun Activity.isUsableForAds(): Boolean = !isFinishing && !isDestroyed

internal fun shouldSkipByFrequencyCap(
    lastShownTimeMs: Long,
    nowMs: Long,
    frequencyCapMs: Long,
): Boolean {
    if (lastShownTimeMs <= 0L || frequencyCapMs <= 0L) return false
    return (nowMs - lastShownTimeMs) < frequencyCapMs
}

private fun AdContentRating.toSdkValue(): String = when (this) {
    AdContentRating.UNSPECIFIED -> RequestConfiguration.MAX_AD_CONTENT_RATING_UNSPECIFIED
    AdContentRating.G -> RequestConfiguration.MAX_AD_CONTENT_RATING_G
    AdContentRating.PG -> RequestConfiguration.MAX_AD_CONTENT_RATING_PG
    AdContentRating.T -> RequestConfiguration.MAX_AD_CONTENT_RATING_T
    AdContentRating.MA -> RequestConfiguration.MAX_AD_CONTENT_RATING_MA
}

private fun AdAgeRestriction.toSdkValue(): AgeRestrictedTreatment = when (this) {
    AdAgeRestriction.UNSPECIFIED -> AgeRestrictedTreatment.UNSPECIFIED
    AdAgeRestriction.TEEN -> AgeRestrictedTreatment.TEEN
    AdAgeRestriction.CHILD -> AgeRestrictedTreatment.CHILD
}
