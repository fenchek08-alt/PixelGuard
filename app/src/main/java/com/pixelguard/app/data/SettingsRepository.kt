package com.pixelguard.app.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CaptionStyle
import com.pixelguard.app.model.CensorSettings
import com.pixelguard.app.model.CensorShape
import com.pixelguard.app.model.CensorStyle
import com.pixelguard.app.model.DetectorEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class SettingsRepository(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("pixelguard_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<CensorSettings> = _settings.asStateFlow()

    private fun loadSettings(): CensorSettings {
        val enabledKeys = prefs.getStringSet(KEY_CATEGORIES, null)
        val categories = if (enabledKeys == null) {
            BodyPartCategory.entries.filter { it.defaultEnabled }.toSet()
        } else {
            BodyPartCategory.entries.filter { it.key in enabledKeys }.toSet()
        }

        val styleKey = prefs.getString(KEY_STYLE, CensorStyle.PIXELATE.key)
        val style = CensorStyle.entries.find { it.key == styleKey } ?: CensorStyle.PIXELATE

        val shapeKey = prefs.getString(KEY_SHAPE, CensorShape.ROUNDED_RECT.key)
        val shape = CensorShape.entries.find { it.key == shapeKey } ?: CensorShape.ROUNDED_RECT

        val captionStyleKey = prefs.getString(KEY_CAPTION_STYLE, CaptionStyle.CLASSIC_RED.key)
        val captionStyle =
            CaptionStyle.entries.find { it.key == captionStyleKey } ?: CaptionStyle.CLASSIC_RED

        val engineKey = prefs.getString(KEY_ENGINE, DetectorEngine.HYBRID.key)
        val engine = DetectorEngine.entries.find { it.key == engineKey } ?: DetectorEngine.HYBRID

        return CensorSettings(
            enabledCategories = categories,
            style = style,
            shape = shape,
            pixelSizeDp = prefs.getInt(KEY_PIXEL_SIZE, 18),
            boxPaddingPercent = prefs.getInt(KEY_PADDING_PERCENT, 20),
            confidenceThreshold = prefs.getFloat(KEY_CONFIDENCE, 0.30f),
            scanIntervalMs = prefs.getLong(KEY_SCAN_INTERVAL, 120L),
            engine = engine,
            videoMode = prefs.getBoolean(KEY_VIDEO_MODE, true),
            mergeNearbyBoxes = prefs.getBoolean(KEY_MERGE_BOXES, true),
            showCaption = prefs.getBoolean(KEY_SHOW_CAPTION, false),
            captionText = prefs.getString(KEY_CAPTION_TEXT, "CENSORED") ?: "CENSORED",
            captionStyle = captionStyle,
            solidColor = prefs.getInt(KEY_SOLID_COLOR, Color.BLACK),
            emojiSticker = prefs.getString(KEY_EMOJI_STICKER, "🔞") ?: "🔞",
            overlayOpacityPercent = prefs.getInt(KEY_OPACITY_PERCENT, 100)
        )
    }

    fun updateSettings(transform: (CensorSettings) -> CensorSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        prefs.edit()
            .putStringSet(KEY_CATEGORIES, updated.enabledCategories.map { it.key }.toSet())
            .putString(KEY_STYLE, updated.style.key)
            .putString(KEY_SHAPE, updated.shape.key)
            .putInt(KEY_PIXEL_SIZE, updated.pixelSizeDp)
            .putInt(KEY_PADDING_PERCENT, updated.boxPaddingPercent)
            .putFloat(KEY_CONFIDENCE, updated.confidenceThreshold)
            .putLong(KEY_SCAN_INTERVAL, updated.scanIntervalMs)
            .putString(KEY_ENGINE, updated.engine.key)
            .putBoolean(KEY_VIDEO_MODE, updated.videoMode)
            .putBoolean(KEY_MERGE_BOXES, updated.mergeNearbyBoxes)
            .putBoolean(KEY_SHOW_CAPTION, updated.showCaption)
            .putString(KEY_CAPTION_TEXT, updated.captionText)
            .putString(KEY_CAPTION_STYLE, updated.captionStyle.key)
            .putInt(KEY_SOLID_COLOR, updated.solidColor)
            .putString(KEY_EMOJI_STICKER, updated.emojiSticker)
            .putInt(KEY_OPACITY_PERCENT, updated.overlayOpacityPercent)
            .apply()
    }

    fun toggleCategory(category: BodyPartCategory, enabled: Boolean) {
        updateSettings { current ->
            val next = current.enabledCategories.toMutableSet()
            if (enabled) next.add(category) else next.remove(category)
            current.copy(enabledCategories = next)
        }
    }

    fun getOnnxModelFile(): File {
        return File(context.filesDir, ONNX_MODEL_FILENAME)
    }

    fun hasOnnxModel(): Boolean {
        val file = getOnnxModelFile()
        if (file.exists() && file.length() > 1_000_000L) return true
        return try {
            context.assets.list("")?.contains(ONNX_MODEL_FILENAME) == true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val ONNX_MODEL_FILENAME = "320n.onnx"
        const val ONNX_MODEL_DOWNLOAD_URL =
            "https://github.com/notAI-tech/NudeNet/raw/v3/nudenet/320n.onnx"

        private const val KEY_CATEGORIES = "enabled_categories"
        private const val KEY_STYLE = "censor_style"
        private const val KEY_SHAPE = "censor_shape"
        private const val KEY_PIXEL_SIZE = "pixel_size_dp"
        private const val KEY_PADDING_PERCENT = "padding_percent"
        private const val KEY_CONFIDENCE = "confidence_threshold"
        private const val KEY_SCAN_INTERVAL = "scan_interval_ms"
        private const val KEY_ENGINE = "detector_engine"
        private const val KEY_VIDEO_MODE = "video_mode"
        private const val KEY_MERGE_BOXES = "merge_boxes"
        private const val KEY_SHOW_CAPTION = "show_caption"
        private const val KEY_CAPTION_TEXT = "caption_text"
        private const val KEY_CAPTION_STYLE = "caption_style"
        private const val KEY_SOLID_COLOR = "solid_color"
        private const val KEY_EMOJI_STICKER = "emoji_sticker"
        private const val KEY_OPACITY_PERCENT = "opacity_percent"
    }
}
