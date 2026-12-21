package org.sumidoku.android.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.sumidoku.android.core.translation.TranslationState
import org.sumidoku.android.core.translation.model.BubbleColors
import org.sumidoku.android.core.translation.model.MangaTranslationLanguage
import org.sumidoku.android.core.translation.model.PageTranslation
import org.sumidoku.android.core.translation.model.TextOrientation

class ReaderTranslationAccess(
    val translations: StateFlow<Map<Long, TranslationState>>,
    val visible: StateFlow<Set<Long>>,
    val regionColors: StateFlow<Map<Long, List<Int>>>,
    val onToggle: (Long) -> Unit,
    val onLongPress: (Long) -> Unit,
)

val LocalReaderTranslation = staticCompositionLocalOf<ReaderTranslationAccess?> { null }

private data class DisplayRect(val left: Float, val top: Float, val width: Float, val height: Float)

/** Draw inside Coil's successful content slot so the overlay has exactly the image's layout bounds. */
@Composable
fun PageTranslationOverlay(
    pageIndex: Long,
    imageSize: Size,
    contentScale: ContentScale,
    alignment: Alignment,
    modifier: Modifier = Modifier,
) {
    val access = LocalReaderTranslation.current ?: return
    val translations by access.translations.collectAsStateWithLifecycle()
    val visible by access.visible.collectAsStateWithLifecycle()
    val colors by access.regionColors.collectAsStateWithLifecycle()
    if (pageIndex !in visible) return
    val state = translations[pageIndex] as? TranslationState.Ready ?: return
    MangaTranslationOverlay(
        translation = state.translation,
        regionColors = colors[pageIndex].orEmpty(),
        imageSize = imageSize,
        contentScale = contentScale,
        alignment = alignment,
        modifier = modifier,
    )
}

@Composable
private fun MangaTranslationOverlay(
    translation: PageTranslation,
    regionColors: List<Int>,
    imageSize: Size,
    contentScale: ContentScale,
    alignment: Alignment,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (imageSize.width <= 0f || imageSize.height <= 0f) return@BoxWithConstraints
        val containerWidth = constraints.maxWidth.toFloat()
        val containerHeight = constraints.maxHeight.toFloat()
        if (containerWidth <= 0f || containerHeight <= 0f) return@BoxWithConstraints
        val rect = displayedRect(containerWidth, containerHeight, imageSize, contentScale, alignment)
        val density = LocalDensity.current
        val translated = translation.translations.associateBy { it.id }

        translation.blocks.forEachIndexed { index, block ->
            val text = translated[block.id]?.text?.takeIf { it.isNotBlank() } ?: block.text
            if (text.isBlank()) return@forEachIndexed
            val region = block.region
            val left = rect.left + region.left * rect.width
            val top = rect.top + region.top * rect.height
            val width = region.width * rect.width
            val height = region.height * rect.height
            if (width < 4f || height < 4f) return@forEachIndexed
            val background = Color(regionColors.getOrNull(index) ?: 0xFFFDFDFD.toInt())
            val textColor = Color(BubbleColors.textColorOn(background.toArgb()))
            with(density) {
                val geometry = textTightBubbleGeometry(width.toDp().value, height.toDp().value)
                val feather = geometry.featherDp.dp.toPx()
                Box(
                    Modifier
                        .offset { IntOffset((left - feather).toInt(), (top - feather).toInt()) }
                        .size((width + feather * 2).toDp(), (height + feather * 2).toDp()),
                ) {
                    FeatheredBubble(
                        color = background,
                        featherPx = feather,
                        coverBleedPx = geometry.coverBleedDp.dp.toPx(),
                        cornerPx = geometry.cornerRadiusDp.dp.toPx(),
                        modifier = Modifier.fillMaxSize(),
                    )
                    val textModifier = Modifier.fillMaxSize().padding(
                        horizontal = (geometry.featherDp + geometry.textInsetXDp).dp,
                        vertical = (geometry.featherDp + geometry.textInsetYDp).dp,
                    )
                    if (block.orientation == TextOrientation.Vertical &&
                        MangaTranslationLanguage.supportsVerticalLayout(translation.targetLanguage)
                    ) {
                        VerticalBubbleText(text, textColor, textModifier)
                    } else {
                        HorizontalBubbleText(text, textColor, textModifier)
                    }
                }
            }
        }
    }
}

private fun displayedRect(
    containerWidth: Float,
    containerHeight: Float,
    image: Size,
    scale: ContentScale,
    alignment: Alignment,
): DisplayRect {
    val uniform = when (scale) {
        ContentScale.Fit -> minOf(containerWidth / image.width, containerHeight / image.height)
        ContentScale.FillWidth -> containerWidth / image.width
        ContentScale.FillHeight -> containerHeight / image.height
        ContentScale.Crop -> maxOf(containerWidth / image.width, containerHeight / image.height)
        ContentScale.Inside -> minOf(1f, containerWidth / image.width, containerHeight / image.height)
        ContentScale.None -> 1f
        else -> minOf(containerWidth / image.width, containerHeight / image.height)
    }
    val width = if (scale == ContentScale.FillBounds) containerWidth else image.width * uniform
    val height = if (scale == ContentScale.FillBounds) containerHeight else image.height * uniform
    val offset = alignment.align(
        IntSize(width.toInt(), height.toInt()),
        IntSize(containerWidth.toInt(), containerHeight.toInt()),
        LayoutDirection.Ltr,
    )
    return DisplayRect(offset.x.toFloat(), offset.y.toFloat(), width, height)
}

@Composable
private fun FeatheredBubble(
    color: Color,
    featherPx: Float,
    coverBleedPx: Float,
    cornerPx: Float,
    modifier: Modifier,
) {
    androidx.compose.foundation.Canvas(modifier) {
        if (size.width < 8f || size.height < 8f) return@Canvas
        val feather = minOf(featherPx, (minOf(size.width, size.height) - 1f) / 2f)
        if (feather <= 0f) return@Canvas
        val bitmap = android.graphics.Bitmap.createBitmap(
            size.width.toInt(), size.height.toInt(), android.graphics.Bitmap.Config.ARGB_8888,
        )
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            maskFilter = android.graphics.BlurMaskFilter(feather, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        val bleed = coverBleedPx.coerceIn(0f, maxOf(0f, feather - 1f))
        canvas.drawRoundRect(
            feather - bleed, feather - bleed,
            size.width - feather + bleed, size.height - feather + bleed,
            cornerPx, cornerPx, paint,
        )
        drawImage(bitmap.asImageBitmap())
    }
}

@Composable
private fun HorizontalBubbleText(text: String, textColor: Color, modifier: Modifier) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        val heightPx = with(density) { maxHeight.toPx() }.toInt().coerceAtLeast(1)
        val minSize = with(density) { 8.dp.toPx() }
        val preferredMinSize = with(density) { 12.dp.toPx() }
        val maxSize = with(density) { 17.dp.toPx() }
        val readableSize = with(density) { 16.dp.toPx() }
        val fit = remember(text, widthPx, heightPx, density.density) {
            BubbleTextFit.horizontalTextFit(
                text, widthPx, heightPx, minSize, preferredMinSize, maxSize, readableSize,
            )
        }
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            fit.layout.paint.color = textColor.toArgb()
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.translate(size.width / 2f, size.height / 2f)
                native.scale(fit.scale, fit.scale)
                native.translate(-size.width / 2f, -size.height / 2f)
                native.translate(
                    (size.width - fit.layout.width) / 2f,
                    (size.height - fit.layout.height) / 2f,
                )
                // Draw the exact StaticLayout used for fitting: same medium typeface and line spacing.
                fit.layout.draw(native)
                native.restore()
            }
        }
    }
}

/** Vertical bubble: top-aligned columns, upright glyphs, advancing right-to-left like CoreText. */
@Composable
private fun VerticalBubbleText(text: String, textColor: Color, modifier: Modifier) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        val heightPx = with(density) { maxHeight.toPx() }.toInt().coerceAtLeast(1)
        val minSize = with(density) { 8.dp.toPx() }
        val preferredMinSize = with(density) { 12.dp.toPx() }
        val maxSize = with(density) { 17.dp.toPx() }
        val readableSize = with(density) { 16.dp.toPx() }
        val paint = remember {
            android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 500, false)
            }
        }
        val fit = remember(text, widthPx, heightPx, density.density) {
            BubbleTextFit.verticalTextFit(
                paint, text, widthPx, heightPx, minSize, preferredMinSize, maxSize, readableSize,
            )
        }
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            paint.color = textColor.toArgb()
            paint.textSize = fit.textSize
            paint.textAlign = android.graphics.Paint.Align.LEFT
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.save()
                native.translate(size.width / 2f, size.height / 2f)
                native.scale(fit.scale, fit.scale)
                native.translate(-size.width / 2f, -size.height / 2f)
                val right = (size.width + fit.totalWidth) / 2f
                val top = (size.height - fit.totalHeight) / 2f
                for (glyph in fit.glyphs) {
                    val glyphWidth = paint.measureText(glyph.text)
                    val columnRight = right - glyph.column * fit.columnWidth
                    val x = columnRight - (fit.columnWidth + glyphWidth) / 2f
                    val baseline = top - fit.fontMetrics.ascent + glyph.row * fit.lineHeight
                    native.drawText(glyph.text, x, baseline, paint)
                }
                native.restore()
            }
        }
    }
}

@Composable
fun MangaTranslationButton(pageIndex: Long, modifier: Modifier = Modifier) {
    val access = LocalReaderTranslation.current ?: return
    val translations by access.translations.collectAsStateWithLifecycle()
    val visible by access.visible.collectAsStateWithLifecycle()
    val state = translations[pageIndex]
    val showing = pageIndex in visible
    val busy = state is TranslationState.Loading
    val borderColor = if (showing) {
        Color.White.copy(alpha = 0.65f)
    } else {
        Color.Black.copy(alpha = 0.18f)
    }
    val iconColor = when {
        state is TranslationState.Error -> Color(0xFFD32F2F)
        showing -> Color.White
        else -> Color(0xFF1A1A1A)
    }
    Box(
        modifier = modifier
            .shadow(4.dp, CircleShape)
            .size(36.dp)
            .clip(CircleShape)
            .background(if (showing) Color.Black.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.88f))
            .border(1.dp, borderColor, CircleShape)
            .pointerInput(pageIndex) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.firstOrNull { it.id == down.id }?.pressed == false) return@withTimeoutOrNull true
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    }
                    if (up == null) {
                        access.onLongPress(pageIndex)
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                        }
                    } else {
                        access.onToggle(pageIndex)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = iconColor)
        } else {
            Icon(
                Icons.Outlined.Translate,
                contentDescription = stringResource(R.string.reader_translate_page),
                tint = iconColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
