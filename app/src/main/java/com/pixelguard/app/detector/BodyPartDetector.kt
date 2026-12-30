package com.pixelguard.app.detector

import android.graphics.Bitmap
import android.graphics.RectF
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.CensorSettings
import kotlin.math.max
import kotlin.math.min

interface BodyPartDetector {
    val name: String
    val isReady: Boolean
    suspend fun detect(bitmap: Bitmap, settings: CensorSettings): List<CensorBox>
    fun close()
}

object BoxUtils {
    fun expandAndClamp(
        rect: RectF,
        paddingPercent: Int,
        maxWidth: Float,
        maxHeight: Float
    ): RectF {
        if (paddingPercent <= 0) {
            return RectF(
                rect.left.coerceIn(0f, maxWidth),
                rect.top.coerceIn(0f, maxHeight),
                rect.right.coerceIn(0f, maxWidth),
                rect.bottom.coerceIn(0f, maxHeight)
            )
        }
        val padW = rect.width() * (paddingPercent / 100f)
        val padH = rect.height() * (paddingPercent / 100f)
        return RectF(
            (rect.left - padW).coerceIn(0f, maxWidth),
            (rect.top - padH).coerceIn(0f, maxHeight),
            (rect.right + padW).coerceIn(0f, maxWidth),
            (rect.bottom + padH).coerceIn(0f, maxHeight)
        )
    }

    fun nms(boxes: List<CensorBox>, iouThreshold: Float = 0.45f): List<CensorBox> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedByDescending { it.confidence }.toMutableList()
        val selected = mutableListOf<CensorBox>()

        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            selected.add(best)
            val iterator = sorted.iterator()
            while (iterator.hasNext()) {
                val other = iterator.next()
                if (best.category == other.category && iou(best.rect, other.rect) > iouThreshold) {
                    iterator.remove()
                }
            }
        }
        return selected
    }

    /**
     * Merges nearby or overlapping boxes of the same category so there are no gaps
     * (e.g. between left/right parts or duplicate detections).
     */
    fun mergeNearbyBoxes(boxes: List<CensorBox>, gapPx: Float = 16f): List<CensorBox> {
        if (boxes.size <= 1) return boxes
        val remaining = boxes.toMutableList()
        val merged = mutableListOf<CensorBox>()

        while (remaining.isNotEmpty()) {
            var current = remaining.removeAt(0)
            var changed = true
            while (changed) {
                changed = false
                val it = remaining.iterator()
                while (it.hasNext()) {
                    val other = it.next()
                    if (current.category == other.category && areCloseOrOverlapping(current.rect, other.rect, gapPx)) {
                        val union = RectF(
                            min(current.rect.left, other.rect.left),
                            min(current.rect.top, other.rect.top),
                            max(current.rect.right, other.rect.right),
                            max(current.rect.bottom, other.rect.bottom)
                        )
                        current = current.copy(
                            rect = union,
                            confidence = max(current.confidence, other.confidence)
                        )
                        it.remove()
                        changed = true
                    }
                }
            }
            merged.add(current)
        }
        return merged
    }

    private fun areCloseOrOverlapping(a: RectF, b: RectF, gapPx: Float): Boolean {
        return a.left - gapPx <= b.right &&
            a.right + gapPx >= b.left &&
            a.top - gapPx <= b.bottom &&
            a.bottom + gapPx >= b.top
    }

    fun iou(a: RectF, b: RectF): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = max(0f, interRight - interLeft)
        val interH = max(0f, interBottom - interTop)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val areaA = a.width() * a.height()
        val areaB = b.width() * b.height()
        return interArea / (areaA + areaB - interArea + 1e-6f)
    }
}
