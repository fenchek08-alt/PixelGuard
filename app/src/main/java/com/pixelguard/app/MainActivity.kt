package com.pixelguard.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pixelguard.app.data.ModelDownloader
import com.pixelguard.app.data.SettingsRepository
import com.pixelguard.app.model.BodyPartCategory
import com.pixelguard.app.model.CaptionStyle
import com.pixelguard.app.model.CensorShape
import com.pixelguard.app.model.CensorStyle
import com.pixelguard.app.model.DetectorEngine
import com.pixelguard.app.service.ScreenCensorService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var settingsRepo: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsRepo = SettingsRepository(applicationContext)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PixelGuardScreen(settingsRepo = settingsRepo)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PixelGuardScreen(settingsRepo: SettingsRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val settings by settingsRepo.settings.collectAsState()
    val serviceState by ScreenCensorService.state.collectAsState()

    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasNotifPerm by remember { mutableStateOf(checkNotifPermission(context)) }
    var hasOnnxModel by remember { mutableStateOf(settingsRepo.hasOnnxModel()) }
    var downloadState by remember {
        mutableStateOf<ModelDownloader.DownloadState>(ModelDownloader.DownloadState.Idle)
    }

    val overlayLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasOverlayPerm = Settings.canDrawOverlays(context)
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotifPerm = granted
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(context, ScreenCensorService::class.java).apply {
                action = ScreenCensorService.ACTION_START
                putExtra(ScreenCensorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCensorService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(context, intent)
        } else {
            Toast.makeText(context, "Нужно разрешение на захват экрана", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PixelGuard", fontWeight = FontWeight.Bold)
                        Text(
                            "Пикселизация поверх приложений, сайтов и видео",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            // 1. Main Start/Stop Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (serviceState.isRunning) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (serviceState.isRunning) {
                            "Защита активна (${serviceState.activeEngine})"
                        } else {
                            "Защита выключена"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (serviceState.isRunning) {
                            "Скрыто областей сейчас: ${serviceState.detectedCount}"
                        } else {
                            "Работает поверх браузера, мессенджеров и видеоплееров"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Button(
                        onClick = {
                            if (serviceState.isRunning) {
                                context.startService(
                                    Intent(context, ScreenCensorService::class.java)
                                        .setAction(ScreenCensorService.ACTION_STOP)
                                )
                            } else {
                                if (!Settings.canDrawOverlays(context)) {
                                    Toast.makeText(
                                        context,
                                        "Сначала разрешите показ поверх других окон",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    return@Button
                                }
                                val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                                    as MediaProjectionManager
                                projectionLauncher.launch(mgr.createScreenCaptureIntent())
                            }
                        },
                        colors = if (serviceState.isRunning) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = if (serviceState.isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (serviceState.isRunning) "Остановить" else "Запустить пикселизацию")
                    }
                }
            }

            // 2. Permissions Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Разрешения",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    PermissionRow(
                        title = "Поверх других приложений",
                        granted = hasOverlayPerm,
                        onRequest = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            overlayLauncher.launch(intent)
                        }
                    )

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        PermissionRow(
                            title = "Уведомления (для работы в фоне)",
                            granted = hasNotifPerm,
                            onRequest = {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        )
                    }
                }
            }

            // 3. AI Model & Video Tracking Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Распознавание и видео-режим",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (hasOnnxModel) {
                            "NudeNet ONNX (320n.onnx) загружен — в режиме «Гибрид» работает вместе с ML Kit."
                        } else {
                            "Сейчас работает встроенный ML Kit. Для точного скрытия всех частей тела скачайте NudeNet (320n.onnx, ~12 МБ)."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )

                    if (!hasOnnxModel) {
                        when (val st = downloadState) {
                            is ModelDownloader.DownloadState.Progress -> {
                                LinearProgressIndicator(
                                    progress = { st.percent / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("Загрузка: ${st.percent}%", style = MaterialTheme.typography.labelSmall)
                            }

                            is ModelDownloader.DownloadState.Error -> {
                                Text(
                                    "Ошибка загрузки: ${st.message}",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            else -> Unit
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    downloadState = ModelDownloader.DownloadState.Progress(0)
                                    val res = ModelDownloader.downloadOnnxModel(
                                        url = SettingsRepository.ONNX_MODEL_DOWNLOAD_URL,
                                        destFile = settingsRepo.getOnnxModelFile(),
                                        onProgress = { pct ->
                                            downloadState = ModelDownloader.DownloadState.Progress(pct)
                                        }
                                    )
                                    if (res.isSuccess) {
                                        hasOnnxModel = true
                                        downloadState = ModelDownloader.DownloadState.Success
                                        if (serviceState.isRunning) {
                                            context.startService(
                                                Intent(context, ScreenCensorService::class.java)
                                                    .setAction(ScreenCensorService.ACTION_RELOAD_MODEL)
                                            )
                                        }
                                    } else {
                                        downloadState = ModelDownloader.DownloadState.Error(
                                            res.exceptionOrNull()?.message ?: "Неизвестная ошибка"
                                        )
                                    }
                                }
                            },
                            enabled = downloadState !is ModelDownloader.DownloadState.Progress,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Скачать NudeNet 320n.onnx (бесплатно)")
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        DetectorEngine.entries.forEach { eng ->
                            FilterChip(
                                selected = settings.engine == eng,
                                onClick = {
                                    settingsRepo.updateSettings { it.copy(engine = eng) }
                                },
                                label = { Text(eng.titleRu) }
                            )
                        }
                    }

                    HorizontalDivider()

                    ToggleRow(
                        title = "Видео-режим (плавный трекинг)",
                        subtitle = "Быстрое обновление и предсказание движения в видео",
                        checked = settings.videoMode,
                        onCheckedChange = { v ->
                            settingsRepo.updateSettings { it.copy(videoMode = v) }
                        }
                    )

                    ToggleRow(
                        title = "Объединять близкие области",
                        subtitle = "Убирает зазоры между соседними зонами",
                        checked = settings.mergeNearbyBoxes,
                        onCheckedChange = { v ->
                            settingsRepo.updateSettings { it.copy(mergeNearbyBoxes = v) }
                        }
                    )
                }
            }

            // 4. Body parts selection
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "Какие части тела перекрывать",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    BodyPartCategory.entries.forEachIndexed { idx, category ->
                        if (idx > 0) HorizontalDivider()
                        ToggleRow(
                            title = category.titleRu,
                            subtitle = category.subtitleRu,
                            checked = category in settings.enabledCategories,
                            onCheckedChange = { checked ->
                                settingsRepo.toggleCategory(category, checked)
                            }
                        )
                    }
                }
            }

            // 5. Visual Style, Shapes & Captions
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Стиль цензуры и надписи",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Text("Способ перекрытия", style = MaterialTheme.typography.labelMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        CensorStyle.entries.forEach { st ->
                            FilterChip(
                                selected = settings.style == st,
                                onClick = {
                                    settingsRepo.updateSettings { it.copy(style = st) }
                                },
                                label = { Text(st.titleRu) }
                            )
                        }
                    }

                    if (settings.style == CensorStyle.EMOJI_STICKER) {
                        Text("Выберите стикер", style = MaterialTheme.typography.labelMedium)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            listOf("🔞", "🙈", "⬛", "🔒", "❤️", "✨", "🚫").forEach { emoji ->
                                FilterChip(
                                    selected = settings.emojiSticker == emoji,
                                    onClick = {
                                        settingsRepo.updateSettings { it.copy(emojiSticker = emoji) }
                                    },
                                    label = { Text(emoji) }
                                )
                            }
                        }
                    }

                    if (settings.style == CensorStyle.SOLID_COLOR) {
                        Text("Цвет заливки", style = MaterialTheme.typography.labelMedium)
                        val colorChoices = listOf(
                            "Чёрный" to Color.BLACK,
                            "Белый" to Color.WHITE,
                            "Розовый" to Color.rgb(255, 45, 130),
                            "Красный" to Color.rgb(210, 25, 35)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            colorChoices.forEach { (label, colorInt) ->
                                FilterChip(
                                    selected = settings.solidColor == colorInt,
                                    onClick = {
                                        settingsRepo.updateSettings { it.copy(solidColor = colorInt) }
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    Text("Форма области", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CensorShape.entries.forEach { sh ->
                            FilterChip(
                                selected = settings.shape == sh,
                                onClick = {
                                    settingsRepo.updateSettings { it.copy(shape = sh) }
                                },
                                label = { Text(sh.titleRu) }
                            )
                        }
                    }

                    HorizontalDivider()

                    ToggleRow(
                        title = "Надпись поверх цензуры",
                        subtitle = "Показывать плашку с текстом по центру области",
                        checked = settings.showCaption,
                        onCheckedChange = { v ->
                            settingsRepo.updateSettings { it.copy(showCaption = v) }
                        }
                    )

                    if (settings.showCaption) {
                        OutlinedTextField(
                            value = settings.captionText,
                            onValueChange = { txt ->
                                settingsRepo.updateSettings { it.copy(captionText = txt.take(24)) }
                            },
                            label = { Text("Текст надписи") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            listOf("CENSORED", "18+", "ЗАКРЫТО", "PRIVATE", "NOPE").forEach { preset ->
                                FilterChip(
                                    selected = settings.captionText == preset,
                                    onClick = {
                                        settingsRepo.updateSettings { it.copy(captionText = preset) }
                                    },
                                    label = { Text(preset) }
                                )
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            CaptionStyle.entries.forEach { cs ->
                                FilterChip(
                                    selected = settings.captionStyle == cs,
                                    onClick = {
                                        settingsRepo.updateSettings { it.copy(captionStyle = cs) }
                                    },
                                    label = { Text(cs.titleRu) }
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    Text(
                        "Размер пикселя: ${settings.pixelSizeDp} dp",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = settings.pixelSizeDp.toFloat(),
                        onValueChange = { v ->
                            settingsRepo.updateSettings { it.copy(pixelSizeDp = v.roundToInt()) }
                        },
                        valueRange = 8f..48f
                    )

                    Text(
                        "Плотность перекрытия: ${settings.overlayOpacityPercent}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = settings.overlayOpacityPercent.toFloat(),
                        onValueChange = { v ->
                            settingsRepo.updateSettings { it.copy(overlayOpacityPercent = v.roundToInt()) }
                        },
                        valueRange = 50f..100f
                    )

                    Text(
                        "Запас вокруг области: +${settings.boxPaddingPercent}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = settings.boxPaddingPercent.toFloat(),
                        onValueChange = { v ->
                            settingsRepo.updateSettings { it.copy(boxPaddingPercent = v.roundToInt()) }
                        },
                        valueRange = 0f..60f
                    )

                    Text(
                        "Порог уверенности: ${(settings.confidenceThreshold * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = settings.confidenceThreshold,
                        onValueChange = { v ->
                            settingsRepo.updateSettings { it.copy(confidenceThreshold = v) }
                        },
                        valueRange = 0.20f..0.75f
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onRequest: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.bodyMedium)
        }
        if (!granted) {
            OutlinedButton(onClick = onRequest) {
                Text("Разрешить")
            }
        }
    }
}

private fun checkNotifPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}
