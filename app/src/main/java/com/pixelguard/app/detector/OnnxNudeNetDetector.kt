package com.pixelguard.app.detector

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.pixelguard.app.data.SettingsRepository
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CensorBox
import com.pixelguard.app.model.CensorSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * On-device YOLOv8 NudeNet v3 (320n.onnx) detector powered by ONNX Runtime.
 */
class OnnxNudeNetDetector(
    private val context: Context,
    private val modelFile: File
) : BodyPartDetector {

    override val name: String = "NudeNet ONNX"

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var inputName: String = "images"

    override val isReady: Boolean
        get() = ortSession != null

    init {
        tryLoadModel()
    }

    fun tryLoadModel(): Boolean {
        if (ortSession != null) return true
        return try {
            val bytes = when {
                modelFile.exists() && modelFile.length() > 1_000_000L -> modelFile.readBytes()
                context.assets.list("")?.contains(SettingsRepository.ONNX_MODEL_FILENAME) == true -> {
                    context.assets.open(SettingsRepository.ONNX_MODEL_FILENAME).use { it.readBytes() }
                }
                else -> return false
            }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val session = env.createSession(bytes, opts)
            ortEnv = env
            ortSession = session
            inputName = session.inputNames.firstOrNull() ?: "images"
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun detect(bitmap: Bitmap, settings: CensorSettings): List<CensorBox> =
        withContext(Dispatchers.Default) {
            val session = ortSession ?: return@withContext emptyList()
            val env = ortEnv ?: return@withContext emptyList()

            val srcW = bitmap.width.toFloat()
            val srcH = bitmap.height.toFloat()
            val scale = min(INPUT_SIZE / srcW, INPUT_SIZE / srcH)
            val scaledW = (srcW * scale).toInt().coerceAtLeast(1)
            val scaledH = (srcH * scale).toInt().coerceAtLeast(1)
            val padX = (INPUT_SIZE - scaledW) / 2f
            val padY = (INPUT_SIZE - scaledH) / 2f

            // Letterbox bitmap to 320x320
            val letterbox = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(letterbox)
            canvas.drawColor(Color.rgb(114, 114, 114))
            val resized = Bitmap.createScaledBitmap(bitmap, scaledW, scaledH, true)
            canvas.drawBitmap(resized, padX, padY, null)
            if (resized !== bitmap) resized.recycle()

            val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
            letterbox.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
            letterbox.recycle()

            // Convert ARGB to NCHW float32 [0..1]
            val planeSize = INPUT_SIZE * INPUT_SIZE
            val floatBuffer = FloatBuffer.allocate(3 * planeSize)
            val rOffset = 0
            val gOffset = planeSize
            val bOffset = 2 * planeSize
            val arr = floatBuffer.array()

            for (i in 0 until planeSize) {
                val px = pixels[i]
                arr[rOffset + i] = ((px shr 16) and 0xFF) / 255f
                arr[gOffset + i] = ((px shr 8) and 0xFF) / 255f
                arr[bOffset + i] = (px and 0xFF) / 255f
            }

            val inputTensor = OnnxTensor.createTensor(
                env,
                floatBuffer,
                longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
            )

            val rawBoxes = mutableListOf<CensorBox>()

            inputTensor.use { tensor ->
                session.run(mapOf(inputName to tensor)).use { results ->
                    val outputTensor = results[0] as? OnnxTensor ?: return@withContext emptyList()
                    val shape = outputTensor.info.shape
                    val data = outputTensor.floatBuffer

                    // YOLOv8 output is typically [1, 4 + numClasses, numAnchors]
                    // Handle both [1, C, N] and [1, N, C]
                    if (shape.size == 3) {
                        val dim1 = shape[1].toInt()
                        val dim2 = shape[2].toInt()
                        val channelsFirst = dim1 < dim2 // e.g. [1, 22, 2100]
                        val numClasses = if (channelsFirst) dim1 - 4 else dim2 - 4
                        val numAnchors = if (channelsFirst) dim2 else dim1

                        val flat = FloatArray(data.remaining())
                        data.get(flat)

                        for (a in 0 until numAnchors) {
                            var bestClass = -1
                            var bestScore = settings.confidenceThreshold

                            for (c in 0 until min(numClasses, NUDENET_CLASSES.size)) {
                                val score = if (channelsFirst) {
                                    flat[(4 + c) * numAnchors + a]
                                } else {
                                    flat[a * (4 + numClasses) + (4 + c)]
                                }
                                if (score > bestScore) {
                                    bestScore = score
                                    bestClass = c
                                }
                            }

                            if (bestClass < 0) continue
                            val className = NUDENET_CLASSES[bestClass]
                            val category = CLASS_TO_CATEGORY[className] ?: continue
                            if (category !in settings.enabledCategories) continue

                            val cx: Float
                            val cy: Float
                            val bw: Float
                            val bh: Float
                            if (channelsFirst) {
                                cx = flat[0 * numAnchors + a]
                                cy = flat[1 * numAnchors + a]
                                bw = flat[2 * numAnchors + a]
                                bh = flat[3 * numAnchors + a]
                            } else {
                                val base = a * (4 + numClasses)
                                cx = flat[base + 0]
                                cy = flat[base + 1]
                                bw = flat[base + 2]
                                bh = flat[base + 3]
                            }

                            // Un-letterbox back to original bitmap coordinates
                            val left = ((cx - bw / 2f) - padX) / scale
                            val top = ((cy - bh / 2f) - padY) / scale
                            val right = ((cx + bw / 2f) - padX) / scale
                            val bottom = ((cy + bh / 2f) - padY) / scale

                            val clamped = BoxUtils.expandAndClamp(
                                RectF(left, top, right, bottom),
                                settings.boxPaddingPercent,
                                srcW,
                                srcH
                            )
                            if (clamped.width() > 4f && clamped.height() > 4f) {
                                rawBoxes.add(
                                    CensorBox(
                                        rect = clamped,
                                        category = category,
                                        confidence = bestScore,
                                        label = className
                                    )
                                )
                            }
                        }
                    }
                }
            }

            BoxUtils.nms(rawBoxes, iouThreshold = 0.45f)
        }

    override fun close() {
        try {
            ortSession?.close()
        } catch (_: Exception) {
        }
        ortSession = null
    }

    companion object {
        private const val INPUT_SIZE = 320

        private val NUDENET_CLASSES = listOf(
            "FEMALE_GENITALIA_COVERED",
            "FACE_FEMALE",
            "BUTTOCKS_EXPOSED",
            "FEMALE_BREAST_EXPOSED",
            "FEMALE_GENITALIA_EXPOSED",
            "MALE_BREAST_EXPOSED",
            "ANUS_EXPOSED",
            "FEET_EXPOSED",
            "BELLY_COVERED",
            "FEET_COVERED",
            "ARMPITS_COVERED",
            "ARMPITS_EXPOSED",
            "FACE_MALE",
            "BELLY_EXPOSED",
            "MALE_GENITALIA_EXPOSED",
            "ANUS_COVERED",
            "FEMALE_BREAST_COVERED",
            "BUTTOCKS_COVERED"
        )

        private val CLASS_TO_CATEGORY = mapOf(
            "FEMALE_BREAST_EXPOSED" to BodyPartCategory.BREAST_EXPOSED,
            "MALE_BREAST_EXPOSED" to BodyPartCategory.BREAST_EXPOSED,
            "FEMALE_BREAST_COVERED" to BodyPartCategory.BREAST_COVERED,
            "FEMALE_GENITALIA_EXPOSED" to BodyPartCategory.GENITALIA_EXPOSED,
            "MALE_GENITALIA_EXPOSED" to BodyPartCategory.GENITALIA_EXPOSED,
            "ANUS_EXPOSED" to BodyPartCategory.GENITALIA_EXPOSED,
            "FEMALE_GENITALIA_COVERED" to BodyPartCategory.GENITALIA_COVERED,
            "ANUS_COVERED" to BodyPartCategory.GENITALIA_COVERED,
            "BUTTOCKS_EXPOSED" to BodyPartCategory.BUTTOCKS_EXPOSED,
            "BUTTOCKS_COVERED" to BodyPartCategory.BUTTOCKS_COVERED,
            "BELLY_EXPOSED" to BodyPartCategory.BELLY_EXPOSED,
            "BELLY_COVERED" to BodyPartCategory.BELLY_EXPOSED,
            "ARMPITS_EXPOSED" to BodyPartCategory.ARMPITS_EXPOSED,
            "ARMPITS_COVERED" to BodyPartCategory.ARMPITS_EXPOSED,
            "FEET_EXPOSED" to BodyPartCategory.FEET_EXPOSED,
            "FEET_COVERED" to BodyPartCategory.FEET_EXPOSED,
            "FACE_FEMALE" to BodyPartCategory.FACE,
            "FACE_MALE" to BodyPartCategory.FACE
        )
    }
}
