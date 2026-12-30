package com.pixelguard.app.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.pixelguard.app.model.CaptionStyle
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.CensorSettings
import com.pixelguard.app.model.CensorShape
import com.pixelguard.app.model.CensorStyle
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen non-touchable overlay View that renders mosaic pixelation,
 * glitch pixelation, frosted blur, solid colors, emoji stickers, and caption badges.
 */
class CensorOverlayView(context: Context) : View(context) {

    private var boxes: List<CensorBox> = emptyList()
    private var settings: CensorSettings = CensorSettings()
    private var sourceBitmap: Bitmap? = null
    private var scaleX: Float = 1f
    private var scaleY: Float = 1f

    private val blockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(80, 255, 255, 255)
    }

    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val tempRect = RectF()
    private val dstRect = RectF()
    private val clipPath = Path()
    private val badgeRect = RectF()

    fun updateOverlay(
        newBoxes: List<CensorBox>,
        frameBitmap: Bitmap?,
        bitmapToScreenScaleX: Float,
        bitmapToScreenScaleY: Float,
        newSettings: CensorSettings
    ) {
        this.boxes = newBoxes
        this.settings = newSettings
        this.scaleX = bitmapToScreenScaleX
        this.scaleY = bitmapToScreenScaleY

        val needsBitmap = newBoxes.isNotEmpty() &&
            newSettings.style != CensorStyle.SOLID_COLOR

        val old = this.sourceBitmap
        if (needsBitmap && frameBitmap != null && !frameBitmap.isRecycled) {
            this.sourceBitmap = frameBitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else if (!needsBitmap) {
            this.sourceBitmap = null
        }
        if (old != null && old !== this.sourceBitmap) {
            old.recycle()
        }

        postInvalidate()
    }

    fun updateBoxesOnly(predictedBoxes: List<CensorBox>) {
        this.boxes = predictedBoxes
        postInvalidate()
    }

    fun clearOverlay() {
        boxes = emptyList()
        sourceBitmap?.recycle()
        sourceBitmap = null
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (boxes.isEmpty()) return

        val density = resources.displayMetrics.density
        val baseBlockPx = max(8f, settings.pixelSizeDp * density)
        val alpha = ((settings.overlayOpacityPercent.coerceIn(20, 100) / 100f) * 255).toInt()

        for (box in boxes) {
            tempRect.set(
                box.rect.left * scaleX,
                box.rect.top * scaleY,
                box.rect.right * scaleX,
                box.rect.bottom * scaleY
            )
            if (tempRect.width() < 4f || tempRect.height() < 4f) continue

            val saveCount = canvas.save()
            clipPath.reset()
            when (settings.shape) {
                CensorShape.RECTANGLE -> clipPath.addRect(tempRect, Path.Direction.CW)
                CensorShape.ROUNDED_RECT -> {
                    val radius = min(tempRect.width(), tempRect.height()) * 0.16f
                    clipPath.addRoundRect(tempRect, radius, radius, Path.Direction.CW)
                }
                CensorShape.OVAL -> clipPath.addOval(tempRect, Path.Direction.CW)
            }
            canvas.clipPath(clipPath)

            when (settings.style) {
                CensorStyle.SOLID_COLOR -> {
                    solidPaint.color = withAlpha(settings.solidColor, alpha)
                    canvas.drawRect(tempRect, solidPaint)
                }

                CensorStyle.PIXELATE -> {
                    drawMosaic(canvas, tempRect, baseBlockPx, darkTint = false, glitch = false, alpha = alpha)
                }

                CensorStyle.PIXELATE_HEAVY -> {
                    drawMosaic(canvas, tempRect, baseBlockPx * 1.55f, darkTint = false, glitch = true, alpha = alpha)
                }

                CensorStyle.BLUR_TINT -> {
                    drawMosaic(canvas, tempRect, baseBlockPx * 1.35f, darkTint = true, glitch = false, alpha = alpha)
                    canvas.drawPath(clipPath, borderPaint)
                }

                CensorStyle.EMOJI_STICKER -> {
                    drawMosaic(canvas, tempRect, baseBlockPx * 1.5f, darkTint = true, glitch = false, alpha = alpha)
                    drawEmoji(canvas, tempRect, settings.emojiSticker, alpha)
                }
            }

            canvas.restoreToCount(saveCount)

            if (settings.showCaption && settings.captionText.isNotBlank()) {
                drawCaptionBadge(canvas, tempRect, settings.captionText.trim(), settings.captionStyle, density)
            }
        }
    }

    private fun drawMosaic(
        canvas: Canvas,
        screenRect: RectF,
        blockSizePx: Float,
        darkTint: Boolean,
        glitch: Boolean,
        alpha: Int
    ) {
        val bmp = sourceBitmap
        if (bmp == null || bmp.isRecycled) {
            solidPaint.color = withAlpha(Color.BLACK, alpha)
            canvas.drawRect(screenRect, solidPaint)
            return
        }

        val cols = ceil((screenRect.width() / blockSizePx).toDouble()).toInt().coerceIn(1, 56)
        val rows = ceil((screenRect.height() / blockSizePx).toDouble()).toInt().coerceIn(1, 56)
        val cellW = screenRect.width() / cols
        val cellH = screenRect.height() / rows

        val bmpW = bmp.width
        val bmpH = bmp.height

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val dstLeft = screenRect.left + c * cellW
                val dstTop = screenRect.top + r * cellH
                val dstRight = min(screenRect.right, dstLeft + cellW + 0.5f)
                val dstBottom = min(screenRect.bottom, dstTop + cellH + 0.5f)

                val sampleX1 = (((dstLeft + cellW * 0.25f)) / scaleX).toInt().coerceIn(0, bmpW - 1)
                val sampleX2 = (((dstLeft + cellW * 0.75f)) / scaleX).toInt().coerceIn(0, bmpW - 1)
                val sampleY1 = (((dstTop + cellH * 0.25f)) / scaleY).toInt().coerceIn(0, bmpH - 1)
                val sampleY2 = (((dstTop + cellH * 0.75f)) / scaleY).toInt().coerceIn(0, bmpH - 1)

                val p1 = bmp.getPixel(sampleX1, sampleY1)
                val p2 = bmp.getPixel(sampleX2, sampleY1)
                val p3 = bmp.getPixel(sampleX1, sampleY2)
                val p4 = bmp.getPixel(sampleX2, sampleY2)

                var red = (Color.red(p1) + Color.red(p2) + Color.red(p3) + Color.red(p4)) / 4
                var green = (Color.green(p1) + Color.green(p2) + Color.green(p3) + Color.green(p4)) / 4
                var blue = (Color.blue(p1) + Color.blue(p2) + Color.blue(p3) + Color.blue(p4)) / 4

                if (darkTint) {
                    red = (red * 0.42f).toInt()
                    green = (green * 0.42f).toInt()
                    blue = (blue * 0.42f).toInt()
                } else if (glitch && (r + c) % 3 == 0) {
                    // Subtle contrast/tint variation for heavy glitch look
                    red = (red * 0.85f).toInt()
                    blue = min(255, (blue * 1.12f).toInt())
                }

                blockPaint.color = Color.argb(alpha, red, green, blue)
                dstRect.set(dstLeft, dstTop, dstRight, dstBottom)
                canvas.drawRect(dstRect, blockPaint)
            }
        }
    }

    private fun drawEmoji(canvas: Canvas, rect: RectF, emoji: String, alpha: Int) {
        val textSize = (min(rect.width(), rect.height()) * 0.58f).coerceIn(28f, 220f)
        emojiPaint.textSize = textSize
        emojiPaint.alpha = alpha
        val fm = emojiPaint.fontMetrics
        val centerY = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(emoji, rect.centerX(), centerY, emojiPaint)
    }

    private fun drawCaptionBadge(
        canvas: Canvas,
        rect: RectF,
        text: String,
        style: CaptionStyle,
        density: Float
    ) {
        val targetWidth = rect.width() * 0.82f
        var textSize = (min(rect.height() * 0.28f, 22f * density)).coerceAtLeast(10f * density)
        badgeTextPaint.textSize = textSize

        val measuredW = badgeTextPaint.measureText(text)
        if (measuredW > targetWidth && measuredW > 0f) {
            textSize = (textSize * (targetWidth / measuredW)).coerceAtLeast(8f * density)
            badgeTextPaint.textSize = textSize
        }

        val finalW = badgeTextPaint.measureText(text)
        val padH = 10f * density
        val padV = 5f * density
        val fm = badgeTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val badgeW = min(rect.width() * 0.94f, finalW + padH * 2f)
        val badgeH = min(rect.height() * 0.7f, textH + padV * 2f)

        badgeRect.set(
            rect.centerX() - badgeW / 2f,
            rect.centerY() - badgeH / 2f,
            rect.centerX() + badgeW / 2f,
            rect.centerY() + badgeH / 2f
        )

        when (style) {
            CaptionStyle.CLASSIC_RED -> {
                badgeBgPaint.color = Color.argb(235, 210, 20, 35)
                badgeBorderPaint.color = Color.WHITE
                badgeTextPaint.color = Color.WHITE
            }
            CaptionStyle.BLACK_BOX -> {
                badgeBgPaint.color = Color.argb(240, 15, 15, 18)
                badgeBorderPaint.color = Color.WHITE
                badgeTextPaint.color = Color.WHITE
            }
            CaptionStyle.NEON_PINK -> {
                badgeBgPaint.color = Color.argb(235, 255, 30, 130)
                badgeBorderPaint.color = Color.argb(255, 255, 220, 240)
                badgeTextPaint.color = Color.WHITE
            }
        }

        val corner = 6f * density
        canvas.drawRoundRect(badgeRect, corner, corner, badgeBgPaint)
        canvas.drawRoundRect(badgeRect, corner, corner, badgeBorderPaint)

        val textY = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, badgeRect.centerX(), textY, badgeTextPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        sourceBitmap?.recycle()
        sourceBitmap = null
    }
}
