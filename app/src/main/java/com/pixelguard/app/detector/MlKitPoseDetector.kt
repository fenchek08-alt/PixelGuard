package com.pixelguard.app.detector

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.CensorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max

/**
 * Built-in offline detector using Google ML Kit Pose + Face Detection.
 */
class MlKitPoseDetector : BodyPartDetector {

    override val name: String = "ML Kit (встроенный)"
    override val isReady: Boolean = true

    private val poseClient = PoseDetection.getClient(
        PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build()
    )

    private val faceClient = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.06f)
            .build()
    )

    override suspend fun detect(bitmap: Bitmap, settings: CensorSettings): List<CensorBox> =
        withContext(Dispatchers.Default) {
            val image = InputImage.fromBitmap(bitmap, 0)
            val boxes = mutableListOf<CensorBox>()
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()

            if (BodyPartCategory.FACE in settings.enabledCategories) {
                val faces = awaitFaces(image)
                for (face in faces) {
                    val rect = BoxUtils.expandAndClamp(
                        RectF(face.boundingBox),
                        settings.boxPaddingPercent,
                        w,
                        h
                    )
                    boxes.add(CensorBox(rect, BodyPartCategory.FACE, 0.92f, "MLKIT_FACE"))
                }
            }

            val needPose = settings.enabledCategories.any { it != BodyPartCategory.FACE }
            if (needPose) {
                val pose = awaitPose(image)
                if (pose != null) {
                    extractPoseRegions(pose, settings, w, h, boxes)
                }
            }

            boxes
        }

    private fun extractPoseRegions(
        pose: Pose,
        settings: CensorSettings,
        w: Float,
        h: Float,
        out: MutableList<CensorBox>
    ) {
        val ls = pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER)
        val rs = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER)
        val lh = pose.getPoseLandmark(PoseLandmark.LEFT_HIP)
        val rh = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP)
        val minConf = settings.confidenceThreshold.coerceIn(0.30f, 0.70f)

        // Chest / Breast region
        if ((BodyPartCategory.BREAST_EXPOSED in settings.enabledCategories ||
                BodyPartCategory.BREAST_COVERED in settings.enabledCategories) &&
            ls != null && rs != null && ls.inFrameLikelihood >= minConf && rs.inFrameLikelihood >= minConf
        ) {
            val shoulderWidth = abs(ls.position.x - rs.position.x).coerceAtLeast(36f)
            val torsoH = if (lh != null && rh != null) {
                abs(((lh.position.y + rh.position.y) / 2f) - ((ls.position.y + rs.position.y) / 2f))
            } else {
                shoulderWidth * 1.4f
            }
            val topY = (ls.position.y + rs.position.y) / 2f + torsoH * 0.06f
            val bottomY = topY + torsoH * 0.38f
            val leftX = minOf(ls.position.x, rs.position.x) - shoulderWidth * 0.12f
            val rightX = maxOf(ls.position.x, rs.position.x) + shoulderWidth * 0.12f

            val rect = BoxUtils.expandAndClamp(
                RectF(leftX, topY, rightX, bottomY),
                settings.boxPaddingPercent,
                w,
                h
            )
            out.add(
                CensorBox(
                    rect,
                    BodyPartCategory.BREAST_EXPOSED,
                    minOf(ls.inFrameLikelihood, rs.inFrameLikelihood),
                    "MLKIT_CHEST"
                )
            )
        }

        // Belly region
        if (BodyPartCategory.BELLY_EXPOSED in settings.enabledCategories &&
            ls != null && rs != null && lh != null && rh != null &&
            ls.inFrameLikelihood >= minConf && lh.inFrameLikelihood >= minConf
        ) {
            val midShoulderY = (ls.position.y + rs.position.y) / 2f
            val midHipY = (lh.position.y + rh.position.y) / 2f
            val topY = midShoulderY + (midHipY - midShoulderY) * 0.40f
            val bottomY = midHipY - (midHipY - midShoulderY) * 0.04f
            val leftX = minOf(ls.position.x, rs.position.x, lh.position.x, rh.position.x)
            val rightX = maxOf(ls.position.x, rs.position.x, lh.position.x, rh.position.x)
            val rect = BoxUtils.expandAndClamp(
                RectF(leftX, topY, rightX, bottomY),
                settings.boxPaddingPercent,
                w,
                h
            )
            out.add(CensorBox(rect, BodyPartCategory.BELLY_EXPOSED, 0.7f, "MLKIT_BELLY"))
        }

        // Hip / Genitalia / Buttocks region
        if ((BodyPartCategory.GENITALIA_EXPOSED in settings.enabledCategories ||
                BodyPartCategory.GENITALIA_COVERED in settings.enabledCategories ||
                BodyPartCategory.BUTTOCKS_EXPOSED in settings.enabledCategories ||
                BodyPartCategory.BUTTOCKS_COVERED in settings.enabledCategories) &&
            lh != null && rh != null && lh.inFrameLikelihood >= minConf && rh.inFrameLikelihood >= minConf
        ) {
            val hipWidth = abs(lh.position.x - rh.position.x).coerceAtLeast(32f)
            val centerY = (lh.position.y + rh.position.y) / 2f
            val leftX = minOf(lh.position.x, rh.position.x) - hipWidth * 0.38f
            val rightX = maxOf(lh.position.x, rh.position.x) + hipWidth * 0.38f
            val topY = centerY - hipWidth * 0.35f
            val bottomY = centerY + hipWidth * 0.70f
            val rect = BoxUtils.expandAndClamp(
                RectF(leftX, topY, rightX, bottomY),
                settings.boxPaddingPercent,
                w,
                h
            )
            out.add(
                CensorBox(
                    rect,
                    BodyPartCategory.GENITALIA_EXPOSED,
                    minOf(lh.inFrameLikelihood, rh.inFrameLikelihood),
                    "MLKIT_HIPS"
                )
            )
        }

        // Feet region
        if (BodyPartCategory.FEET_EXPOSED in settings.enabledCategories) {
            addFootBox(
                pose.getPoseLandmark(PoseLandmark.LEFT_ANKLE)?.position,
                pose.getPoseLandmark(PoseLandmark.LEFT_FOOT_INDEX)?.position,
                pose.getPoseLandmark(PoseLandmark.LEFT_ANKLE)?.inFrameLikelihood ?: 0f,
                minConf, settings.boxPaddingPercent, w, h, out
            )
            addFootBox(
                pose.getPoseLandmark(PoseLandmark.RIGHT_ANKLE)?.position,
                pose.getPoseLandmark(PoseLandmark.RIGHT_FOOT_INDEX)?.position,
                pose.getPoseLandmark(PoseLandmark.RIGHT_ANKLE)?.inFrameLikelihood ?: 0f,
                minConf, settings.boxPaddingPercent, w, h, out
            )
        }
    }

    private fun addFootBox(
        ankle: PointF?,
        toe: PointF?,
        conf: Float,
        minConf: Float,
        paddingPercent: Int,
        w: Float,
        h: Float,
        out: MutableList<CensorBox>
    ) {
        if (ankle == null || conf < minConf) return
        val tx = toe?.x ?: ankle.x
        val ty = toe?.y ?: (ankle.y + 30f)
        val size = max(abs(tx - ankle.x), 45f)
        val rect = BoxUtils.expandAndClamp(
            RectF(
                minOf(ankle.x, tx) - size * 0.4f,
                minOf(ankle.y, ty) - size * 0.4f,
                maxOf(ankle.x, tx) + size * 0.4f,
                maxOf(ankle.y, ty) + size * 0.4f
            ),
            paddingPercent,
            w,
            h
        )
        out.add(CensorBox(rect, BodyPartCategory.FEET_EXPOSED, conf, "MLKIT_FOOT"))
    }

    private suspend fun awaitPose(image: InputImage): Pose? =
        suspendCancellableCoroutine { cont ->
            poseClient.process(image)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }

    private suspend fun awaitFaces(image: InputImage) =
        suspendCancellableCoroutine { cont ->
            faceClient.process(image)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
        }

    override fun close() {
        poseClient.close()
        faceClient.close()
    }
}
