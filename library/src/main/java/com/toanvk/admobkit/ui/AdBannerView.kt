package com.toanvk.admobkit.ui

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.SvgDecoder
import com.toanvk.admobkit.AdMobKit
import com.toanvk.admobkit.BannerAdController
import com.toanvk.admobkit.BannerAdState
import com.toanvk.admobkit.BannerSize
import com.toanvk.admobkit.FallbackBannerItem
import com.toanvk.admobkit.LocalBannerAdController
import com.toanvk.admobkit.nextCarouselIndex
import com.toanvk.admobkit.rememberBannerAdController
import com.toanvk.admobkit.toCoilModel
import kotlinx.coroutines.delay

private val STANDARD_BANNER_HEIGHT = 50.dp
private val STANDARD_BANNER_MAX_WIDTH = 320.dp
private val ADAPTIVE_BANNER_MAX_WIDTH = 600.dp
private const val MIN_ROTATE_INTERVAL_MS = 3_000L

/**
 * Giữ một [ImageLoader] dùng chung cho banner fallback để tránh tạo mới và rò rỉ thread pool/cache
 * mỗi lần Carousel vào lại composition.
 */
private object FallbackImageLoader {
    @Volatile
    private var instance: ImageLoader? = null

    fun get(context: Context): ImageLoader =
        instance ?: synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components { add(SvgDecoder.Factory()) }
                .build()
                .also { instance = it }
        }
}

/**
 * Banner quảng cáo AdMob chuẩn 320×50 dùng trong Compose:
 * - Quản lý vòng đời `AdView` (`resume`, `pause`, `destroy`) qua [BannerAdController] gắn với Activity.
 * - Tách biệt nội dung phía trên bằng đường kẻ mảnh + khoảng đệm chống bấm nhầm.
 * - Giữ cố định chiều cao 50dp tránh nhảy layout.
 * - Hiển thị Skeleton loading khi đang tải và carousel thông tin mặc định khi lỗi.
 *
 * [widthDp]: với [BannerSize.ADAPTIVE], chiều rộng dùng để tính kích thước banner; mặc định đo theo vùng chứa
 * thực tế (không phải toàn màn hình), nên đặt trong layout hẹp vẫn đúng.
 */
@Composable
fun AdBannerView(
    modifier: Modifier = Modifier,
    adUnitId: String = AdMobKit.currentConfig.defaultBannerAdUnitId,
    fallbackItems: List<FallbackBannerItem> = AdMobKit.currentConfig.defaultFallbackItems,
    rotateIntervalMs: Long = AdMobKit.currentConfig.fallbackRotateIntervalMs,
    bannerSize: BannerSize = AdMobKit.currentConfig.bannerSize,
    widthDp: Int? = null,
    controller: BannerAdController? = null,
) {
    val adsEnabled by AdMobKit.adsEnabled.collectAsStateWithLifecycle()
    if (!adsEnabled) return

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val measuredWidthDp = widthDp
            ?: maxWidth.value.takeIf { it.isFinite() && it > 0f }?.toInt()
        AdBannerContent(
            adUnitId = adUnitId,
            fallbackItems = fallbackItems,
            rotateIntervalMs = rotateIntervalMs,
            bannerSize = bannerSize,
            widthDp = measuredWidthDp,
            controller = controller,
        )
    }
}

@Composable
private fun AdBannerContent(
    adUnitId: String,
    fallbackItems: List<FallbackBannerItem>,
    rotateIntervalMs: Long,
    bannerSize: BannerSize,
    widthDp: Int?,
    controller: BannerAdController?,
) {
    val resolvedUnitId = adUnitId.ifBlank { AdMobKit.currentConfig.defaultBannerAdUnitId }
    val scopedController = LocalBannerAdController.current?.takeIf {
        it.resolvedAdUnitId == resolvedUnitId && it.bannerSize == bannerSize
    }
    val activeController = controller
        ?: scopedController
        ?: rememberBannerAdController(adUnitId = resolvedUnitId, bannerSize = bannerSize, widthDp = widthDp)

    val bannerState by activeController.bannerAdState.collectAsStateWithLifecycle()
    val contentMaxWidth = if (activeController.bannerSize == BannerSize.ADAPTIVE) {
        ADAPTIVE_BANNER_MAX_WIDTH
    } else {
        STANDARD_BANNER_MAX_WIDTH
    }

    AdBannerContainer(
        bannerState = bannerState,
        fallbackItems = fallbackItems,
        rotateIntervalMs = rotateIntervalMs,
        bannerHeight = activeController.bannerHeightDp.dp,
        contentMaxWidth = contentMaxWidth,
    ) {
        key(activeController) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    FrameLayout(context).apply {
                        activeController.getAdView()?.let { adView ->
                            (adView.parent as? ViewGroup)?.removeView(adView)
                            addView(adView)
                        }
                    }
                },
                update = { container ->
                    val adView = activeController.getAdView()
                    if (adView != null && adView.parent !== container) {
                        (adView.parent as? ViewGroup)?.removeView(adView)
                        container.removeAllViews()
                        container.addView(adView)
                    }
                },
            )
        }
    }
}

@Composable
internal fun AdBannerContainer(
    bannerState: BannerAdState,
    fallbackItems: List<FallbackBannerItem>,
    rotateIntervalMs: Long,
    modifier: Modifier = Modifier,
    bannerHeight: Dp = STANDARD_BANNER_HEIGHT,
    contentMaxWidth: Dp = STANDARD_BANNER_MAX_WIDTH,
    adContent: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(bannerHeight),
            contentAlignment = Alignment.Center,
        ) {
            adContent()

            when (bannerState) {
                BannerAdState.LOADING -> BannerSkeleton(contentMaxWidth = contentMaxWidth)
                BannerAdState.FAILED -> BannerFallbackCarousel(
                    items = fallbackItems,
                    rotateIntervalMs = rotateIntervalMs,
                    contentMaxWidth = contentMaxWidth,
                )
                BannerAdState.LOADED -> Unit
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun BannerSkeleton(
    contentMaxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "adkit_banner_skeleton")
    val shimmerProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "adkit_shimmer_progress",
    )

    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    val highlightColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val brush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(x = -300f + shimmerProgress * 900f, y = 0f),
        end = Offset(x = shimmerProgress * 900f, y = 100f),
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(brush),
        )
    }
}

@Composable
private fun BannerFallbackCarousel(
    items: List<FallbackBannerItem>,
    rotateIntervalMs: Long,
    contentMaxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
        )
        return
    }

    var currentIndex by remember(items) { mutableIntStateOf(0) }
    val effectiveIntervalMs = rotateIntervalMs.coerceAtLeast(MIN_ROTATE_INTERVAL_MS)

    // Chỉ tự động xoay vòng khi có từ 2 item trở lên
    if (items.size > 1) {
        LaunchedEffect(items, effectiveIntervalMs) {
            while (true) {
                delay(effectiveIntervalMs)
                currentIndex = nextCarouselIndex(currentIndex, items.size)
            }
        }
    }

    val context = LocalContext.current
    val svgImageLoader = remember(context) { FallbackImageLoader.get(context) }

    val currentItem = items[currentIndex.coerceIn(0, items.lastIndex)]

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = currentItem,
            transitionSpec = {
                fadeIn(animationSpec = tween(300)) togetherWith fadeOut(animationSpec = tween(300))
            },
            label = "adkit_fallback_carousel",
        ) { item ->
            FallbackBannerCard(
                item = item,
                imageLoader = svgImageLoader,
                contentMaxWidth = contentMaxWidth,
            )
        }
    }
}

@Composable
private fun FallbackBannerCard(
    item: FallbackBannerItem,
    imageLoader: ImageLoader,
    contentMaxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .widthIn(max = contentMaxWidth)
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (item.logo != null) {
            AsyncImage(
                model = item.logo.toCoilModel(),
                imageLoader = imageLoader,
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                colorFilter = if (item.tintLogo) {
                    ColorFilter.tint(MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AdBannerLoadingPreview() {
    MaterialTheme {
        AdBannerContainer(
            bannerState = BannerAdState.LOADING,
            fallbackItems = emptyList(),
            rotateIntervalMs = 4_000L,
            adContent = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun AdBannerFallbackNoLogoPreview() {
    MaterialTheme {
        AdBannerContainer(
            bannerState = BannerAdState.FAILED,
            fallbackItems = listOf(
                FallbackBannerItem(
                    title = "Mẹo ôn thi GPLX",
                    description = "Nắm chắc 60 câu điểm liệt để tránh bị đánh trượt oan.",
                    logo = null,
                ),
            ),
            rotateIntervalMs = 4_000L,
            adContent = {},
        )
    }
}
