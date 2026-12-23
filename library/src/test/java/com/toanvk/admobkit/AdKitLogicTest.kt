package com.toanvk.admobkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdKitLogicTest {

    @Test
    fun `nextCarouselIndex returns 0 when zero or one item`() {
        assertEquals(0, nextCarouselIndex(currentIndex = 0, itemCount = 0))
        assertEquals(0, nextCarouselIndex(currentIndex = 0, itemCount = 1))
        assertEquals(0, nextCarouselIndex(currentIndex = 2, itemCount = 1))
    }

    @Test
    fun `nextCarouselIndex wraps around cleanly for multiple items`() {
        assertEquals(1, nextCarouselIndex(currentIndex = 0, itemCount = 3))
        assertEquals(2, nextCarouselIndex(currentIndex = 1, itemCount = 3))
        assertEquals(0, nextCarouselIndex(currentIndex = 2, itemCount = 3))
    }

    @Test
    fun `BannerLogo toCoilModel normalizes asset paths`() {
        assertEquals(
            "file:///android_asset/logos/tip.svg",
            BannerLogo.Asset("logos/tip.svg").toCoilModel(),
        )
        assertEquals(
            "file:///android_asset/logos/tip.svg",
            BannerLogo.Asset("/logos/tip.svg").toCoilModel(),
        )
        assertEquals(
            "file:///android_asset/logos/tip.svg",
            BannerLogo.Asset("file:///android_asset/logos/tip.svg").toCoilModel(),
        )
        assertEquals(
            "https://example.com/logo.svg",
            BannerLogo.Url("https://example.com/logo.svg").toCoilModel(),
        )
    }

    @Test
    fun `shouldSkipByFrequencyCap enforces cooldown window`() {
        val cap = 5 * 60 * 1000L
        assertFalse(shouldSkipByFrequencyCap(lastShownTimeMs = 0L, nowMs = 10_000L, frequencyCapMs = cap))
        assertTrue(shouldSkipByFrequencyCap(lastShownTimeMs = 100_000L, nowMs = 200_000L, frequencyCapMs = cap))
        assertFalse(shouldSkipByFrequencyCap(lastShownTimeMs = 100_000L, nowMs = 100_000L + cap, frequencyCapMs = cap))
        assertFalse(shouldSkipByFrequencyCap(lastShownTimeMs = 100_000L, nowMs = 110_000L, frequencyCapMs = 0L))
    }

    @Test
    fun `shouldRetryBanner respects max retries and disabled delay`() {
        assertTrue(shouldRetryBanner(retryCount = 0, maxRetries = 3, retryDelayMs = 30_000L))
        assertTrue(shouldRetryBanner(retryCount = 2, maxRetries = 3, retryDelayMs = 30_000L))
        assertFalse(shouldRetryBanner(retryCount = 3, maxRetries = 3, retryDelayMs = 30_000L))
        assertFalse(shouldRetryBanner(retryCount = 0, maxRetries = 3, retryDelayMs = 0L))
        assertFalse(shouldRetryBanner(retryCount = 0, maxRetries = 0, retryDelayMs = 30_000L))
    }

    @Test
    fun `AdKitConfig defaults are safe for shared use`() {
        val cfg = AdKitConfig()
        assertTrue(cfg.adsEnabled)
        assertEquals(BannerSize.STANDARD, cfg.bannerSize)
        assertTrue(cfg.interstitialLoadTimeoutMs > 0L)
        assertTrue(cfg.interstitialCacheMaxAgeMs > 0L)
        assertTrue(cfg.bannerMaxRetries > 0)
        assertTrue(cfg.defaultFallbackItems.isEmpty())
    }

    @Test
    fun `isInterstitialCacheExpired respects cache max age`() {
        val maxAge = 55 * 60 * 1000L
        assertFalse(isInterstitialCacheExpired(loadedAtMs = 1_000L, nowMs = 1_000L + 60_000L, maxAgeMs = maxAge))
        assertTrue(isInterstitialCacheExpired(loadedAtMs = 1_000L, nowMs = 1_000L + maxAge, maxAgeMs = maxAge))
        assertFalse(isInterstitialCacheExpired(loadedAtMs = 1_000L, nowMs = 10_000_000L, maxAgeMs = 0L))
    }
}
