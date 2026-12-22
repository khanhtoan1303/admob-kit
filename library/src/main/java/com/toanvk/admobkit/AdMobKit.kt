package com.toanvk.admobkit

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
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

/**
 * Trung tâm quản lý quảng cáo AdMob (Banner singleton + Interstitial frequency-capped).
 */
object AdMobKit {

    @Volatile
    private var isInitialized = false

    @Volatile
    private var config = AdKitConfig()

    private var sharedBannerAdView: AdView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _bannerAdState = MutableStateFlow(BannerAdState.LOADING)
    val bannerAdState: StateFlow<BannerAdState> = _bannerAdState.asStateFlow()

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
     * Chỉ cập nhật cấu hình mà không khởi chạy lại `MobileAds.initialize()`
     * (tiện khi muốn cập nhật fallback hoặc frequency cap sau khi app đã chạy).
     */
    fun updateConfig(config: AdKitConfig) {
        this.config = config
        applyRequestConfiguration(config)
    }

    /**
     * Đánh dấu SDK đã khởi xong và kích hoạt load banner đang chờ nếu có.
     */
    fun markInitialized() {
        isInitialized = true
        mainHandler.post {
            sharedBannerAdView?.let { adView ->
                _bannerAdState.value = BannerAdState.LOADING
                adView.loadAd(AdRequest.Builder().build())
                log("AdMob ready — loading deferred banner ad.")
            }
        }
    }

    /**
     * Lấy đối tượng `AdView` (`320×50 BANNER`) dùng chung xuyên suốt các màn hình.
     */
    fun getSharedBannerAdView(
        context: Context,
        adUnitId: String = config.defaultBannerAdUnitId,
    ): AdView {
        val currentBanner = sharedBannerAdView
        if (currentBanner != null) return currentBanner

        val resolvedUnitId = adUnitId.ifBlank { config.defaultBannerAdUnitId }
        if (resolvedUnitId.isBlank()) {
            log("Banner adUnitId is blank — switching to fallback state.")
            _bannerAdState.value = BannerAdState.FAILED
        } else {
            _bannerAdState.value = BannerAdState.LOADING
        }

        val newBanner = AdView(context.applicationContext).apply {
            setAdSize(AdSize.BANNER)
            if (resolvedUnitId.isNotBlank()) {
                this.adUnitId = resolvedUnitId
            }
            adListener = object : AdListener() {
                override fun onAdLoaded() {
                    _bannerAdState.value = BannerAdState.LOADED
                    log("Banner ad loaded.")
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    _bannerAdState.value = BannerAdState.FAILED
                    log("Banner ad failed to load: ${error.message}")
                }
            }
            if (resolvedUnitId.isNotBlank()) {
                if (isInitialized) {
                    loadAd(AdRequest.Builder().build())
                } else {
                    log("AdMob not yet initialized — banner will load after init.")
                }
            }
        }
        sharedBannerAdView = newBanner
        return newBanner
    }

    /** Preload Interstitial để hiển thị nhanh khi chuyển màn hình. */
    fun preloadInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
    ) {
        val resolvedUnitId = adUnitId.ifBlank { config.defaultInterstitialAdUnitId }
        if (resolvedUnitId.isBlank()) return
        if (isPreloading || (preloadedInterstitial != null && preloadedAdUnitId == resolvedUnitId)) return

        isPreloading = true
        InterstitialAd.load(
            activity,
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
     * Hiển thị Interstitial (ưu tiên bản đã preload) kèm kiểm soát frequency cap.
     * [onDismissed] luôn được gọi sau khi đóng quảng cáo hoặc bỏ qua/lỗi.
     */
    fun loadAndShowInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
        onDismissed: () -> Unit,
    ) {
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
        InterstitialAd.load(
            activity,
            resolvedUnitId,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(interstitialAd: InterstitialAd) {
                    log("Interstitial loaded dynamically.")
                    interstitialAd.fullScreenContentCallback = buildCallback(onDismissed)
                    interstitialAd.show(activity)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    log("Interstitial load failed: ${error.message}")
                    onDismissed()
                }
            },
        )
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

    private fun log(message: String) {
        config.logger?.invoke(message)
    }
}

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
