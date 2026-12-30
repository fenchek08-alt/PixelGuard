package com.pixelguard.app.model

import android.graphics.Color
import android.graphics.RectF

/**
 * High-level body part categories that the user can toggle in settings.
 * Each category maps to one or more NudeNet classes and/or ML Kit pose/face regions.
 */
enum class BodyPartCategory(
    val key: String,
    val titleRu: String,
    val subtitleRu: String,
    val defaultEnabled: Boolean
) {
    BREAST_EXPOSED(
        key = "breast_exposed",
        titleRu = "Грудь (открытая)",
        subtitleRu = "Открытая область груди",
        defaultEnabled = true
    ),
    BREAST_COVERED(
        key = "breast_covered",
        titleRu = "Грудь (прикрытая)",
        subtitleRu = "В белье / купальнике",
        defaultEnabled = false
    ),
    GENITALIA_EXPOSED(
        key = "genitalia_exposed",
        titleRu = "Интимная зона (открытая)",
        subtitleRu = "Нижняя часть (открытая)",
        defaultEnabled = true
    ),
    GENITALIA_COVERED(
        key = "genitalia_covered",
        titleRu = "Интимная зона (прикрытая)",
        subtitleRu = "В белье / купальнике",
        defaultEnabled = false
    ),
    BUTTOCKS_EXPOSED(
        key = "buttocks_exposed",
        titleRu = "Ягодицы (открытые)",
        subtitleRu = "Открытая область ягодиц",
        defaultEnabled = true
    ),
    BUTTOCKS_COVERED(
        key = "buttocks_covered",
        titleRu = "Ягодицы (прикрытые)",
        subtitleRu = "В белье / купальнике",
        defaultEnabled = false
    ),
    BELLY_EXPOSED(
        key = "belly_exposed",
        titleRu = "Живот / талия",
        subtitleRu = "Открытый живот",
        defaultEnabled = false
    ),
    ARMPITS_EXPOSED(
        key = "armpits_exposed",
        titleRu = "Подмышки",
        subtitleRu = "Открытые подмышки",
        defaultEnabled = false
    ),
    FEET_EXPOSED(
        key = "feet_exposed",
        titleRu = "Ступни / ноги",
        subtitleRu = "Открытые ступни",
        defaultEnabled = false
    ),
    FACE(
        key = "face",
        titleRu = "Лицо",
        subtitleRu = "Лицо человека на экране",
        defaultEnabled = false
    )
}

enum class CensorStyle(val key: String, val titleRu: String) {
    PIXELATE("pixelate", "Пиксели (мозаика)"),
    PIXELATE_HEAVY("pixelate_heavy", "Крупные пиксели + глитч"),
    BLUR_TINT("blur_tint", "Матовое стекло"),
    SOLID_COLOR("solid_color", "Сплошной цвет"),
    EMOJI_STICKER("emoji_sticker", "Стикер / Эмодзи")
}

enum class CensorShape(val key: String, val titleRu: String) {
    ROUNDED_RECT("rounded", "Скруглённый"),
    RECTANGLE("rect", "Прямоугольник"),
    OVAL("oval", "Овал / круг")
}

enum class CaptionStyle(val key: String, val titleRu: String) {
    CLASSIC_RED("classic_red", "Красный бейдж"),
    BLACK_BOX("black_box", "Чёрный с белым"),
    NEON_PINK("neon_pink", "Неоновый розовый")
}

enum class DetectorEngine(val key: String, val titleRu: String, val descriptionRu: String) {
    HYBRID("hybrid", "Гибрид (NudeNet + ML Kit)", "Одновременно NudeNet ONNX и ML Kit для лучшего распознавания лица и тела"),
    NUDENET_ONNX("nudenet", "NudeNet ONNX", "Точное распознавание 18 зон тела по модели 320n.onnx"),
    MLKIT_BUILTIN("mlkit", "ML Kit (встроенный)", "Работает без доп. файлов: лицо, грудь, бёдра, ступни")
}

data class CensorBox(
    val rect: RectF,
    val category: BodyPartCategory,
    val confidence: Float,
    val label: String
)

data class CensorSettings(
    val enabledCategories: Set<BodyPartCategory> = BodyPartCategory.entries
        .filter { it.defaultEnabled }
        .toSet(),
    val style: CensorStyle = CensorStyle.PIXELATE,
    val shape: CensorShape = CensorShape.ROUNDED_RECT,
    val pixelSizeDp: Int = 18,
    val boxPaddingPercent: Int = 20,
    val confidenceThreshold: Float = 0.30f,
    val scanIntervalMs: Long = 120L,
    val engine: DetectorEngine = DetectorEngine.HYBRID,
    val videoMode: Boolean = true,
    val mergeNearbyBoxes: Boolean = true,
    val showCaption: Boolean = false,
    val captionText: String = "CENSORED",
    val captionStyle: CaptionStyle = CaptionStyle.CLASSIC_RED,
    val solidColor: Int = Color.BLACK,
    val emojiSticker: String = "🔞",
    val overlayOpacityPercent: Int = 100
)
