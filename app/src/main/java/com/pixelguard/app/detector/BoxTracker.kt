package com.pixelguard.app.detector

import android.graphics.RectF
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CensorBox
import kotlin.math.max
import kotlin.math.min

/**
 * Temporal tracker for video and scrolling:
 * - Smooths box coordinates via EMA so pixelation doesn't jitter.
 * - Tracks velocity (vx, vy) to predict movement between scans in video.
 * - Keeps boxes alive for a short TTL if a single frame misses a detection.
 */
class BoxTracker {

    private data class Track(
        var box: CensorBox,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var lastSeenMs: Long
    )

    private val tracks = mutableListOf<Track>()

    @Synchronized
    fun update(
        detections: List<CensorBox>,
        nowMs: Long,
        videoMode: Boolean,
        mergeNearby: Boolean
    ): List<CensorBox> {
        val ttlMs = if (videoMode) 480L else 320L
        val alpha = if (videoMode) 0.72f else 0.55f

        val matchedTrackIndices = mutableSetOf<Int>()
        val newTracks = mutableListOf<Track>()

        for (det in detections) {
            var bestIdx = -1
            var bestIou = 0.12f

            for (i in tracks.indices) {
                if (i in matchedTrackIndices) continue
                val t = tracks[i]
                if (t.box.category != det.category) continue
                val score = BoxUtils.iou(t.box.rect, det.rect)
                if (score > bestIou) {
                    bestIou = score
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                matchedTrackIndices.add(bestIdx)
                val prev = tracks[bestIdx]
                val dtSec = ((nowMs - prev.lastSeenMs).coerceAtLeast(16L)) / 1000f

                val prevCx = prev.box.rect.centerX()
                val prevCy = prev.box.rect.centerY()
                val newCx = det.rect.centerX()
                val newCy = det.rect.centerY()

                val instVx = (newCx - prevCx) / dtSec
                val instVy = (newCy - prevCy) / dtSec
                val smoothVx = prev.vx * 0.4f + instVx * 0.6f
                val smoothVy = prev.vy * 0.4f + instVy * 0.6f

                val smoothedRect = RectF(
                    lerp(prev.box.rect.left, det.rect.left, alpha),
                    lerp(prev.box.rect.top, det.rect.top, alpha),
                    lerp(prev.box.rect.right, det.rect.right, alpha),
                    lerp(prev.box.rect.bottom, det.rect.bottom, alpha)
                )

                newTracks.add(
                    Track(
                        box = det.copy(rect = smoothedRect),
                        vx = smoothVx,
                        vy = smoothVy,
                        lastSeenMs = nowMs
                    )
                )
            } else {
                newTracks.add(Track(box = det, lastSeenMs = nowMs))
            }
        }

        // Keep unmatched recent tracks alive briefly to prevent blinking
        for (i in tracks.indices) {
            if (i in matchedTrackIndices) continue
            val t = tracks[i]
            val age = nowMs - t.lastSeenMs
            if (age <= ttlMs) {
                newTracks.add(t)
            }
        }

        tracks.clear()
        tracks.addAll(newTracks)

        val active = tracks.map { it.box }
        return if (mergeNearby) BoxUtils.mergeNearbyBoxes(active) else active
    }

    /**
     * Predicts current box positions between detection frames using tracked velocity.
     */
    @Synchronized
    fun predict(nowMs: Long, maxWidth: Float, maxHeight: Float): List<CensorBox> {
        if (tracks.isEmpty()) return emptyList()
        return tracks.map { t ->
            val dtSec = ((nowMs - t.lastSeenMs).coerceIn(0L, 250L)) / 1000f
            val dx = (t.vx * dtSec).coerceIn(-60f, 60f)
            val dy = (t.vy * dtSec).coerceIn(-60f, 60f)
            val r = RectF(
                (t.box.rect.left + dx).coerceIn(0f, maxWidth),
                (t.box.rect.top + dy).coerceIn(0f, maxHeight),
                (t.box.rect.right + dx).coerceIn(0f, maxWidth),
                (t.box.rect.bottom + dy).coerceIn(0f, maxHeight)
            )
            t.box.copy(rect = r)
        }
    }

    @Synchronized
    fun clear() {
        tracks.clear()
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
