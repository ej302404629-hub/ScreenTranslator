package com.screentranslator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var ocrLangSpinner: Spinner
    private lateinit var targetLangInput: EditText
    private lateinit var customPromptInput: EditText

    private val ocrLangCodes = listOf("ja", "en", "ko", "zh")
    private val ocrLangLabels = listOf("日文 (Japanese)", "英文/拉丁語系 (English)", "韓文 (Korean)", "中文 (Chinese)")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(OverlayService.PREFS_NAME, Context.MODE_PRIVATE)
        val pad = (20 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun addLabel(text: String) {
            root.addView(TextView(this).apply {
                this.text = text
                textSize = 14f
                setPadding(0, pad / 2, 0, pad / 6)
            })
        }

        addLabel("Google AI API Key（僅儲存在本機）")
        apiKeyInput = EditText(this).apply {
            hint = "AIzaSy..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString(OverlayService.KEY_API_KEY, ""))
        }
        root.addView(apiKeyInput)

        addLabel("Gemini 模型 ID（預設 gemini-3.5-flash-lite，可改 gemini-3.8-flash）")
        modelInput = EditText(this).apply {
            setText(prefs.getString(OverlayService.KEY_MODEL, OverlayService.DEFAULT_MODEL))
        }
        root.addView(modelInput)

        addLabel("螢幕原文語言（供離線 OCR 辨識用）")
        ocrLangSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                ocrLangLabels
            )
            val savedLang = prefs.getString(OverlayService.KEY_OCR_LANG, "ja")
            val idx = ocrLangCodes.indexOf(savedLang).coerceAtLeast(0)
            setSelection(idx)
        }
        root.addView(ocrLangSpinner)

        addLabel("目標翻譯語言")
        targetLangInput = EditText(this).apply {
            setText(prefs.getString(OverlayService.KEY_TARGET_LANG, "繁體中文（台灣）"))
        }
        root.addView(targetLangInput)

        addLabel("自訂場景提示（選填，例如：這是日文 RPG 遊戲對話，保留角色口氣）")
        customPromptInput = EditText(this).apply {
            hint = "留空則使用標準翻譯"
            setText(prefs.getString(OverlayService.KEY_CUSTOM_PROMPT, ""))
        }
        root.addView(customPromptInput)

        val startBtn = Button(this).apply {
            text = "儲存設定並啟動懸浮翻譯"
            setOnClickListener {
                saveSettings()
                requestPermissionsAndStart()
            }
        }
        root.addView(startBtn)

        val stopBtn = Button(this).apply {
            text = "停止懸浮翻譯服務"
            setOnClickListener {
                val intent = Intent(this@MainActivity, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_STOP
                }
                startService(intent)
                Toast.makeText(this@MainActivity, "已停止翻譯服務", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(stopBtn)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun saveSettings() {
        getSharedPreferences(OverlayService.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(OverlayService.KEY_API_KEY, apiKeyInput.text.toString().trim())
            .putString(OverlayService.KEY_MODEL, modelInput.text.toString().trim())
            .putString(OverlayService.KEY_OCR_LANG, ocrLangCodes[ocrLangSpinner.selectedItemPosition])
            .putString(OverlayService.KEY_TARGET_LANG, targetLangInput.text.toString().trim())
            .putString(OverlayService.KEY_CUSTOM_PROMPT, customPromptInput.text.toString().trim())
            .apply()
    }

    private fun requestPermissionsAndStart() {
        if (apiKeyInput.text.toString().isBlank()) {
            Toast.makeText(this, "請先填入 Google AI API Key", Toast.LENGTH_SHORT).show()
            return
        }

        // 1. 檢查通知權限（Android 13+）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
            return
        }

        // 2. 檢查懸浮窗權限
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "請先允許「顯示在其他應用程式上層」權限", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, REQ_OVERLAY)
            return
        }

        // 3. 要求螢幕擷取權限
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpManager.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATION) {
            requestPermissionsAndStart()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY -> {
                if (Settings.canDrawOverlays(this)) {
                    requestPermissionsAndStart()
                }
            }
            REQ_MEDIA_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    val serviceIntent = Intent(this, OverlayService::class.java).apply {
                        putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                    }
                    startForegroundService(serviceIntent)
                    Toast.makeText(this, "懸浮球已啟動！點擊「譯」即可翻譯畫面", Toast.LENGTH_SHORT).show()
                    moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "需要允許螢幕擷取才能進行翻譯", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        private const val REQ_NOTIFICATION = 100
        private const val REQ_OVERLAY = 101
        private const val REQ_MEDIA_PROJECTION = 102
    }
}
