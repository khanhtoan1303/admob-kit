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
import java.lang.ref.WeakReference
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
    private val inFlightUnitIds = mutableSetOf<String>()
    private val pendingShowWaiters = mutableMapOf<String, MutableList<PendingInterstitialShow>>()

    private class PendingInterstitialShow(
        val activityRef: WeakReference<Activity>,
        val finished: AtomicBoolean,
        val timeoutRunnable: Runnable,
        val onDismissed: () -> Unit,
    )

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
     * Trạng thái request được quản lý thống nhất theo từng Ad Unit ID để tránh gửi request trùng.
     */
    @MainThread
    fun preloadInterstitial(
        activity: Activity,
        adUnitId: String = config.defaultInterstitialAdUnitId,
    ) {
        if (!activity.isUsableForAds()) return

        val resolvedUnitId = adUnitId.ifBlank { config.defaultInterstitialAdUnitId }
        if (resolvedUnitId.isBlank()) return
        if (preloadedInterstitials.containsKey(resolvedUnitId) || !inFlightUnitIds.add(resolvedUnitId)) return

        startInterstitialRequest(
            appContext = activity.applicationContext,
            unitId = resolvedUnitId,
        )
    }

    /**
     * Hiển thị Interstitial (ưu tiên bản đã preload hoặc ghép vào request đang tải của cùng Ad Unit ID)
     * kèm kiểm soát frequency cap và trạng thái [Activity].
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

        val finished = AtomicBoolean(false)
        lateinit var waiter: PendingInterstitialShow
        val timeoutRunnable = Runnable {
            pendingShowWaiters[resolvedUnitId]?.remove(waiter)
            if (pendingShowWaiters[resolvedUnitId]?.isEmpty() == true) {
                pendingShowWaiters.remove(resolvedUnitId)
            }
            if (finished.compareAndSet(false, true)) {
                log("Interstitial load timed out — skipping.")
                onDismissed()
            }
        }
        waiter = PendingInterstitialShow(
            activityRef = WeakReference(activity),
            finished = finished,
            timeoutRunnable = timeoutRunnable,
            onDismissed = onDismissed,
        )
        pendingShowWaiters.getOrPut(resolvedUnitId) { mutableListOf() }.add(waiter)

        val timeoutMs = config.interstitialLoadTimeoutMs
        if (timeoutMs > 0L) mainHandler.postDelayed(timeoutRunnable, timeoutMs)

        if (inFlightUnitIds.add(resolvedUnitId)) {
            log("No preloaded interstitial — loading dynamically ($resolvedUnitId).")
            startInterstitialRequest(
                appContext = activity.applicationContext,
                unitId = resolvedUnitId,
            )
        } else {
            log("Attaching to in-flight interstitial request ($resolvedUnitId).")
        }
    }

    /** Gửi duy nhất 1 request Interstitial cho [unitId] sau khi SDK sẵn sàng. */
    private fun startInterstitialRequest(
        appContext: Context,
        unitId: String,
    ) {
        runWhenInitialized {
            InterstitialAd.load(
                appContext,
                unitId,
                AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        inFlightUnitIds.remove(unitId)
                        val waiters = pendingShowWaiters.remove(unitId).orEmpty()
                        var adConsumed = false

                        for (waiter in waiters) {
                            mainHandler.removeCallbacks(waiter.timeoutRunnable)
                            val targetActivity = waiter.activityRef.get()
                            if (!adConsumed && targetActivity?.isUsableForAds() == true && waiter.finished.compareAndSet(false, true)) {
                                adConsumed = true
                                log("Showing loaded interstitial ($unitId).")
                                ad.fullScreenContentCallback = buildCallback(waiter.onDismissed)
                                ad.show(targetActivity)
                            } else if (waiter.finished.compareAndSet(false, true)) {
                                waiter.onDismissed()
                            }
                        }

                        if (!adConsumed) {
                            log("Interstitial preloaded ($unitId).")
                            preloadedInterstitials[unitId] = ad
                        }
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        inFlightUnitIds.remove(unitId)
                        log("Interstitial load failed ($unitId): ${error.message}")
                        val waiters = pendingShowWaiters.remove(unitId).orEmpty()
                        for (waiter in waiters) {
                            mainHandler.removeCallbacks(waiter.timeoutRunnable)
                            if (waiter.finished.compareAndSet(false, true)) {
                                waiter.onDismissed()
                            }
                        }
                    }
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
            onDismissed()
        }

        override fun onAdFailedToShowFullScreenContent(error: AdError) {
            log("Interstitial failed to show: ${error.message}")
            onDismissed()
        }

        override fun onAdShowedFullScreenContent() {
            log("Interstitial showed fullscreen.")
            lastInterstitialShownTime = System.currentTimeMillis()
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
