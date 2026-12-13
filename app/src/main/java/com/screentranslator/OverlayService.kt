package com.screentranslator

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var floatingBtn: TextView? = null
    private var overlayContainer: FrameLayout? = null
    private var isTranslating = false

    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = 320

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundServiceWithNotification()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            Toast.makeText(this, "無法取得螢幕擷取權限", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initScreenMetrics()
        initMediaProjection(resultCode, resultData)
        setupOverlayContainer()
        setupFloatingButton()

        return START_NOT_STICKY
    }

    private fun startForegroundServiceWithNotification() {
        val channelId = "screen_translator_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            "AI 螢幕翻譯服務",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("AI 螢幕翻譯運作中")
            .setContentText("點擊懸浮球即可即時翻譯畫面")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1001, notification)
        }
    }

    private fun initScreenMetrics() {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi
    }

    private fun initMediaProjection(resultCode: Int, data: Intent) {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)

        // Android 14+ 規定建立 VirtualDisplay 前必須註冊 Callback
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, null)

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "AIScreenTranslator",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun setupOverlayContainer() {
        val container = FrameLayout(this).apply {
            visibility = View.GONE
            setOnClickListener {
                // 點擊任一處清除翻譯覆蓋層
                removeAllViews()
                visibility = View.GONE
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager.addView(container, params)
        overlayContainer = container
    }

    private fun setupFloatingButton() {
        val sizePx = dpToPx(56)
        val btn = TextView(this).apply {
            text = "譯"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E61A73E8"))
                setStroke(dpToPx(2), Color.WHITE)
            }
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - sizePx - dpToPx(16)
            y = screenHeight / 3
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        btn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(btn, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - initialTouchX)
                    val dy = abs(event.rawY - initialTouchY)
                    if (dx < 15 && dy < 15) {
                        triggerTranslation()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(btn, params)
        floatingBtn = btn
    }

    private fun triggerTranslation() {
        if (isTranslating) return

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val apiKey = prefs.getString(KEY_API_KEY, "").orEmpty()
        if (apiKey.isBlank()) {
            Toast.makeText(this, "請先回主畫面輸入 Google AI API Key", Toast.LENGTH_LONG).show()
            return
        }

        val model = prefs.getString(KEY_MODEL, DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
        val ocrLang = prefs.getString(KEY_OCR_LANG, "ja").orEmpty()
        val targetLang = prefs.getString(KEY_TARGET_LANG, "繁體中文（台灣）").orEmpty()
        val customPrompt = prefs.getString(KEY_CUSTOM_PROMPT, "").orEmpty()

        serviceScope.launch {
            isTranslating = true
            try {
                // 1. 隱藏懸浮球與舊覆蓋層，避免截到上次的翻譯結果
                overlayContainer?.removeAllViews()
                overlayContainer?.visibility = View.GONE
                floatingBtn?.visibility = View.INVISIBLE

                // 等待畫面刷新
                delay(200)

                val bitmap = captureScreenBitmap()
                floatingBtn?.visibility = View.VISIBLE
                floatingBtn?.text = "⏳"

                if (bitmap == null) {
                    Toast.makeText(this@OverlayService, "截圖失敗，請再試一次", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                // 2. 離線 ML Kit OCR 抓出文字與座標
                val recognizer = getRecognizer(ocrLang)
                val ocrResult = runOcr(recognizer, bitmap)
                bitmap.recycle()
                recognizer.close()

                val validBlocks = ocrResult.textBlocks.filter {
                    it.text.trim().length >= 2 && it.boundingBox != null
                }

                if (validBlocks.isEmpty()) {
                    Toast.makeText(this@OverlayService, "畫面上沒有偵測到文字", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                // 3. 打包送給 Gemini 翻譯
                val texts = validBlocks.map { it.text.replace("\n", " ").trim() }
                val translationResult = GeminiTranslator.translateBlocks(
                    apiKey = apiKey,
                    model = model,
                    targetLang = targetLang,
                    customPrompt = customPrompt,
                    blocks = texts
                )

                translationResult.onSuccess { translatedMap ->
                    renderTranslations(validBlocks.map { it.boundingBox!! }, translatedMap)
                }.onFailure { err ->
                    Toast.makeText(
                        this@OverlayService,
                        "翻譯失敗：${err.message?.take(80)}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                floatingBtn?.text = "譯"
                isTranslating = false
            }
        }
    }

    private fun captureScreenBitmap(): Bitmap? {
        val image = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val fullBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            fullBitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, screenWidth, screenHeight)
            fullBitmap.recycle()
            cropped
        } finally {
            image.close()
        }
    }

    private fun getRecognizer(lang: String): TextRecognizer {
        return when (lang) {
            "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
            else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
    }

    private suspend fun runOcr(recognizer: TextRecognizer, bitmap: Bitmap) =
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result -> cont.resume(result) }
                .addOnFailureListener { e -> cont.resumeWithException(e) }
        }

    private fun renderTranslations(boxes: List<Rect>, translatedMap: Map<Int, String>) {
        val container = overlayContainer ?: return
        container.removeAllViews()

        boxes.forEachIndexed { index, rect ->
            val translatedText = translatedMap[index]
            if (translatedText.isNullOrBlank()) return@forEachIndexed

            val tv = TextView(this).apply {
                text = translatedText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dpToPx(6), dpToPx(3), dpToPx(6), dpToPx(3))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#D9121212"))
                    cornerRadius = dpToPx(6).toFloat()
                }
            }

            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = rect.left.coerceAtLeast(0)
                topMargin = rect.top.coerceAtLeast(0)
            }
            tv.maxWidth = (screenWidth - lp.leftMargin - dpToPx(8)).coerceAtLeast(dpToPx(80))
            container.addView(tv, lp)
        }

        container.visibility = View.VISIBLE
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        floatingBtn?.let { runCatching { windowManager.removeView(it) } }
        overlayContainer?.let { runCatching { windowManager.removeView(it) } }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }

    companion object {
        const val PREFS_NAME = "ai_screen_translator_prefs"
        const val KEY_API_KEY = "api_key"
        const val KEY_MODEL = "model"
        const val KEY_OCR_LANG = "ocr_lang"
        const val KEY_TARGET_LANG = "target_lang"
        const val KEY_CUSTOM_PROMPT = "custom_prompt"
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

        const val ACTION_STOP = "com.screentranslator.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }
}
