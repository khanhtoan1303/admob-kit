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
}
