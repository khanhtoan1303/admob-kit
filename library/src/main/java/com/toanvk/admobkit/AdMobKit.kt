package com.toanvk.admobkit

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Singleton quản lý cấu hình động, khởi tạo AdMob SDK và Interstitial Ad.
 * Banner AdView được quản lý theo vòng đời Activity/Composable thông qua [BannerAdController].
 */
object AdMobKit {

    private const val STATE_IDLE = 0
    private const val STATE_INITIALIZING = 1
    private const val STATE_INITIALIZED = 2

    @Volatile
    private var config = AdKitConfig()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val initState = AtomicInteger(STATE_IDLE)
    private val initCallbacks = mutableListOf<() -> Unit>()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /** `true` sau khi [initialize] được gọi; dùng để phát hiện quên cấu hình trong Application. */
    @Volatile
    var isConfigured: Boolean = false
        private set

    // Trạng thái Interstitial chỉ được truy cập trên main thread (các hàm public đều @MainThread).
    private var lastInterstitialShownTime = 0L
    private val preloadedInterstitials = mutableMapOf<String, InterstitialAd>()
    private val preloadingUnitIds = mutableSetOf<String>()

    val currentConfig: AdKitConfig
        get() = config

    /**
     * Cập nhật cấu hình và khởi chạy AdMob SDK bất đồng bộ. Gọi trong `Application.onCreate()`.
     *
     * An toàn khi gọi nhiều lần / từ nhiều thread: SDK chỉ được khởi tạo đúng một lần,
     * các lần gọi sau chỉ cập nhật cấu hình. [onInitialized] luôn chạy trên main thread
     * (nếu SDK đã sẵn sàng thì chạy ngay).
     */
    fun initialize(
        context: Context,
        config: AdKitConfig,
        onInitialized: (() -> Unit)? = null,
    ) {
        this.config = config
        isConfigured = true
        applyRequestConfiguration(config)

        if (onInitialized != null) {
            val runNow = synchronized(initCallbacks) {
                if (initState.get() == STATE_INITIALIZED) {
                    true
                } else {
                    initCallbacks.add(onInitialized)
                    false
                }
            }
            if (runNow) mainHandler.post(onInitialized)
        }

        if (!initState.compareAndSet(STATE_IDLE, STATE_INITIALIZING)) {
            log("AdMobKit.initialize() called again — config updated, SDK init skipped.")
            return
        }

        val appContext = context.applicationContext
        initScope.launch {
            MobileAds.initialize(appContext) { status ->
                log("AdMob initialized: ${status.adapterStatusMap}")
                markInitialized()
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

    private fun markInitialized() {
        val callbacks = synchronized(initCallbacks) {
            initState.set(STATE_INITIALIZED)
            initCallbacks.toList().also { initCallbacks.clear() }
        }
        mainHandler.post {
            _isInitialized.value = true
            callbacks.forEach { it() }
        }
    }

    /** Chạy [block] trên main thread sau khi SDK sẵn sàng (chờ nếu chưa xong). */
    private fun runWhenInitialized(block: () -> Unit) {
        mainScope.launch {
            if (!_isInitialized.value) _isInitialized.first { it }
            block()
        }
    }

    /**
     * Preload Interstitial để hiển thị nhanh khi chuyển màn hình. Chờ SDK khởi tạo xong trước khi gửi request.
     * Trạng thái preload được quản lý riêng theo từng Ad Unit ID.
     */
    @MainThread
    fun preloadInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
    ) {
        if (!activity.isUsableForAds()) return

        val resolvedUnitId = adUnitId.ifBlank { config.defaultInterstitialAdUnitId }
        if (resolvedUnitId.isBlank()) return
        if (preloadedInterstitials.containsKey(resolvedUnitId) || !preloadingUnitIds.add(resolvedUnitId)) return

        requestInterstitial(
            appContext = activity.applicationContext,
            unitId = resolvedUnitId,
            onLoaded = { ad ->
                log("Interstitial preloaded ($resolvedUnitId).")
                preloadedInterstitials[resolvedUnitId] = ad
                preloadingUnitIds.remove(resolvedUnitId)
            },
            onFailed = { message ->
                log("Interstitial preload failed ($resolvedUnitId): $message")
                preloadingUnitIds.remove(resolvedUnitId)
            },
        )
    }

    /**
     * Hiển thị Interstitial (ưu tiên bản đã preload) kèm kiểm soát frequency cap và trạng thái [Activity].
     * [onDismissed] luôn được gọi đúng một lần sau khi đóng quảng cáo, bỏ qua, timeout hoặc lỗi.
     */
    @MainThread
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

        val cached = preloadedInterstitials.remove(resolvedUnitId)
        if (cached != null) {
            log("Showing preloaded interstitial.")
            cached.fullScreenContentCallback = buildCallback(onDismissed)
            cached.show(activity)
            return
        }

        log("No preloaded interstitial — loading dynamically.")
        val finished = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (finished.compareAndSet(false, true)) {
                log("Interstitial load timed out — skipping.")
                onDismissed()
            }
        }
        val timeoutMs = config.interstitialLoadTimeoutMs
        if (timeoutMs > 0L) mainHandler.postDelayed(timeoutRunnable, timeoutMs)

        requestInterstitial(
            appContext = activity.applicationContext,
            unitId = resolvedUnitId,
            onLoaded = { ad ->
                mainHandler.removeCallbacks(timeoutRunnable)
                if (finished.get() || !activity.isUsableForAds()) {
                    // Đã quá hạn hoặc Activity đã đóng: giữ lại để dùng lần sau thay vì hiển thị trễ
                    log("Interstitial loaded late/after activity finished — caching for later.")
                    preloadedInterstitials[resolvedUnitId] = ad
                    if (finished.compareAndSet(false, true)) onDismissed()
                } else {
                    log("Interstitial loaded dynamically.")
                    finished.set(true)
                    ad.fullScreenContentCallback = buildCallback(onDismissed)
                    ad.show(activity)
                }
            },
            onFailed = { message ->
                mainHandler.removeCallbacks(timeoutRunnable)
                log("Interstitial load failed: $message")
                if (finished.compareAndSet(false, true)) onDismissed()
            },
        )
    }

    /** Gửi request Interstitial sau khi SDK sẵn sàng. Không giữ tham chiếu Activity. */
    private fun requestInterstitial(
        appContext: Context,
        unitId: String,
        onLoaded: (InterstitialAd) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        runWhenInitialized {
            InterstitialAd.load(
                appContext,
                unitId,
                AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) = onLoaded(ad)

                    override fun onAdFailedToLoad(error: LoadAdError) = onFailed(error.message)
                },
            )
        }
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
