package com.pixelguard.app.detector

import android.graphics.Bitmap
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.CensorSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Combines NudeNet ONNX (accurate 18-class body part detection) with
 * Google ML Kit (fast, reliable face & pose detection) in parallel.
 */
class HybridDetector(
    private val onnxDetector: OnnxNudeNetDetector?,
    private val mlKitDetector: MlKitPoseDetector
) : BodyPartDetector {

    override val name: String
        get() = if (onnxDetector?.isReady == true) {
            "Гибрид (NudeNet + ML Kit)"
        } else {
            "ML Kit (встроенный)"
        }

    override val isReady: Boolean = true

    override suspend fun detect(bitmap: Bitmap, settings: CensorSettings): List<CensorBox> =
        coroutineScope {
            val onnxReady = onnxDetector?.isReady == true
            if (!onnxReady) {
                return@coroutineScope mlKitDetector.detect(bitmap, settings)
            }

            val onnxDeferred = async { onnxDetector!!.detect(bitmap, settings) }

            // Use ML Kit Face Detection in parallel when FACE is enabled,
            // because ML Kit handles small/tilted faces in video very reliably.
            val needMlKitFace = BodyPartCategory.FACE in settings.enabledCategories
            val mlKitDeferred = if (needMlKitFace) {
                async {
                    mlKitDetector.detect(
                        bitmap,
                        settings.copy(enabledCategories = setOf(BodyPartCategory.FACE))
                    )
                }
            } else {
                null
            }

            val combined = mutableListOf<CensorBox>()
            combined.addAll(onnxDeferred.await())
            if (mlKitDeferred != null) {
                combined.addAll(mlKitDeferred.await())
            }

            BoxUtils.nms(combined, iouThreshold = 0.45f)
        }

    override fun close() {
        // Lifecycle managed by ScreenCensorService
    }
}
