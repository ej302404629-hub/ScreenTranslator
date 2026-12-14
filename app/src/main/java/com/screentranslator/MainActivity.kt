package com.screentranslator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var etApiKey: EditText
    private lateinit var spinnerModel: Spinner
    private lateinit var etModel: EditText
    private lateinit var spinnerOcrLang: Spinner
    private lateinit var etTargetLang: EditText
    private lateinit var etCustomPrompt: EditText

    private val modelPresets = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash"
    )
    private val modelPresetLabels = listOf(
        "gemini-3.5-flash-lite（最快／免費額度最高）",
        "gemini-3.8-flash（高一階／翻譯更自然）",
        "自訂模型（使用下方手動輸入欄）"
    )

    private val ocrCodes = listOf("ja", "en", "zh", "ko")
    private val ocrLabels = listOf(
        "日文 (Japanese)",
        "英文/拉丁語系 (English)",
        "中文 (Chinese)",
        "韓文 (Korean)"
    )

    private var isSyncingModelUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(OverlayService.PREFS_NAME, Context.MODE_PRIVATE)
        val savedKey = prefs.getString(OverlayService.KEY_API_KEY, "").orEmpty()
        val savedModel = prefs.getString(OverlayService.KEY_MODEL, OverlayService.DEFAULT_MODEL)
            .orEmpty().ifBlank { OverlayService.DEFAULT_MODEL }
        val savedOcr = prefs.getString(OverlayService.KEY_OCR_LANG, "ja").orEmpty()
        val savedTarget = prefs.getString(OverlayService.KEY_TARGET_LANG, "繁體中文（台灣）").orEmpty()
        val savedPrompt = prefs.getString(OverlayService.KEY_CUSTOM_PROMPT, "").orEmpty()

        val pad = dpToPx(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val titleView = TextView(this).apply {
            text = "AI 螢幕即時翻譯設定"
            textSize = 20f
            setTextColor(Color.parseColor("#1A73E8"))
            setPadding(0, 0, 0, dpToPx(12))
        }
        root.addView(titleView)

        root.addView(makeLabel("Google AI API Key"))
        etApiKey = EditText(this).apply {
            hint = "貼上 AIzaSy... 金鑰"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(savedKey)
        }
        root.addView(etApiKey)

        root.addView(makeLabel("快速切換 Gemini 模型"))
        spinnerModel = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                modelPresetLabels
            )
        }
        root.addView(spinnerModel)

        root.addView(makeLabel("Gemini 模型 ID（可手動輸入覆寫）"))
        etModel = EditText(this).apply {
            hint = OverlayService.DEFAULT_MODEL
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(savedModel)
        }
        root.addView(etModel)

        setupModelSync(savedModel)

        root.addView(makeLabel("螢幕原文語言（離線 OCR）"))
        spinnerOcrLang = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                ocrLabels
            )
            val idx = ocrCodes.indexOf(savedOcr).let { if (it >= 0) it else 0 }
            setSelection(idx)
        }
        root.addView(spinnerOcrLang)

        root.addView(makeLabel("目標翻譯語言"))
        etTargetLang = EditText(this).apply {
            hint = "繁體中文（台灣）"
            setText(savedTarget)
        }
        root.addView(etTargetLang)

        root.addView(makeLabel("自訂場景提示（選填，如遊戲專有名詞）"))
        etCustomPrompt = EditText(this).apply {
            hint = "例如：這是科幻遊戲介面，請保留專有名詞"
            setText(savedPrompt)
        }
        root.addView(etCustomPrompt)

        val btnSave = Button(this).apply {
            text = "儲存設定"
            setOnClickListener { saveSettings(showToast = true) }
        }
        root.addView(btnSave, makeBtnParams(dpToPx(14)))

        val btnStart = Button(this).apply {
            text = "啟動懸浮翻譯球"
            setOnClickListener {
                saveSettings(showToast = false)
                if (etApiKey.text.toString().trim().isBlank()) {
                    Toast.makeText(this@MainActivity, "請先輸入 Google AI API Key", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                ensureOverlayAndCapture()
            }
        }
        root.addView(btnStart, makeBtnParams(dpToPx(8)))

        val btnStop = Button(this).apply {
            text = "停止懸浮服務"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
                Toast.makeText(this@MainActivity, "已停止懸浮翻譯服務", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(btnStop, makeBtnParams(dpToPx(8)))

        val scroll = ScrollView(this).apply {
            addView(root)
        }
        setContentView(scroll)
    }

    private fun setupModelSync(initialModel: String) {
        val initialIdx = modelPresets.indexOf(initialModel).let {
            if (it >= 0) it else modelPresets.size
        }
        isSyncingModelUi = true
        spinnerModel.setSelection(initialIdx, false)
        isSyncingModelUi = false

        spinnerModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (isSyncingModelUi) return
                if (position < modelPresets.size) {
                    val chosen = modelPresets[position]
                    isSyncingModelUi = true
                    etModel.setText(chosen)
                    etModel.setSelection(chosen.length)
                    isSyncingModelUi = false

                    getSharedPreferences(OverlayService.PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(OverlayService.KEY_MODEL, chosen)
                        .apply()
                    Toast.makeText(this@MainActivity, "已切換模型：$chosen", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        etModel.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isSyncingModelUi) return
                val typed = s?.toString()?.trim().orEmpty()
                val matchIdx = modelPresets.indexOf(typed)
                val targetIdx = if (matchIdx >= 0) matchIdx else modelPresets.size
                if (spinnerModel.selectedItemPosition != targetIdx) {
                    isSyncingModelUi = true
                    spinnerModel.setSelection(targetIdx)
                    isSyncingModelUi = false
                }
            }
        })
    }

    private fun saveSettings(showToast: Boolean) {
        val prefs = getSharedPreferences(OverlayService.PREFS_NAME, Context.MODE_PRIVATE)
        val ocrCode = ocrCodes.getOrElse(spinnerOcrLang.selectedItemPosition) { "ja" }
        val modelStr = etModel.text.toString().trim().ifBlank { OverlayService.DEFAULT_MODEL }
        val targetStr = etTargetLang.text.toString().trim().ifBlank { "繁體中文（台灣）" }

        prefs.edit()
            .putString(OverlayService.KEY_API_KEY, etApiKey.text.toString().trim())
            .putString(OverlayService.KEY_MODEL, modelStr)
            .putString(OverlayService.KEY_OCR_LANG, ocrCode)
            .putString(OverlayService.KEY_TARGET_LANG, targetStr)
            .putString(OverlayService.KEY_CUSTOM_PROMPT, etCustomPrompt.text.toString().trim())
            .apply()

        if (showToast) {
            Toast.makeText(this, "設定已儲存（目前模型：$modelStr）", Toast.LENGTH_SHORT).show()
        }
    }

    private fun ensureOverlayAndCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "請允許顯示在其他應用程式上層", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_OVERLAY_PERMISSION)
            return
        }
        requestMediaProjection()
    }

    private fun requestMediaProjection() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpManager.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY_PERMISSION -> {
                if (Settings.canDrawOverlays(this)) {
                    requestMediaProjection()
                } else {
                    Toast.makeText(this, "未授與懸浮視窗權限", Toast.LENGTH_SHORT).show()
                }
            }
            REQ_MEDIA_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    val serviceIntent = Intent(this, OverlayService::class.java).apply {
                        putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                        putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(serviceIntent)
                    } else {
                        startService(serviceIntent)
                    }
                    moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "已取消螢幕擷取授權", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun makeLabel(textStr: String): TextView {
        return TextView(this).apply {
            text = textStr
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dpToPx(10), 0, dpToPx(2))
        }
    }

    private fun makeBtnParams(topMarginPx: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = topMarginPx
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val REQ_OVERLAY_PERMISSION = 101
        private const val REQ_MEDIA_PROJECTION = 102
    }
}
