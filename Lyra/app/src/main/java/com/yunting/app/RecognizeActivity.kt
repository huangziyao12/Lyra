package com.yunting.app

import android.Manifest
import android.annotation.SuppressLint
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class RecognizeActivity : Activity() {
    private lateinit var statusText: android.widget.TextView
    private lateinit var startButton: android.widget.TextView
    private lateinit var micCircle: FrameLayout
    private lateinit var resultHost: LinearLayout
    private var webView: WebView? = null
    private var engineReady = false
    private var pendingStart = false
    private var busy = false
    private var pulse: ObjectAnimator? = null
    private val capturing = AtomicBoolean(false)
    private var capturedSeconds = 3

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFFFCFCFD.toInt(), 0xFFF0F0F5.toInt()),
            )
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = UI.column(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(UI.dp(20), UI.dp(14), UI.dp(20), UI.dp(28))
        }
        val top = UI.row(this)
        top.addView(UI.iconButton(this, Icon.BACK, C.TEXT, 22, 40) { finish() })
        top.addView(UI.text(this, "听歌识曲", 17f, C.TEXT, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UI.dp(4), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        body.addView(top, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(40),
        ))
        body.addView(UI.text(this, "让手机听一小段音乐，找到它", 11f, C.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, UI.dp(8), 0, 0)
        })
        body.addView(UI.gap(this, 34))

        micCircle = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFEC4141.toInt(), 0xFFFF9A9A.toInt()),
            ).apply { shape = GradientDrawable.OVAL }
            elevation = UI.dp(10).toFloat()
            layoutParams = LinearLayout.LayoutParams(UI.dp(156), UI.dp(156))
        }
        micCircle.addView(UI.icon(this, Icon.MIC, Color.WHITE, 58), FrameLayout.LayoutParams(
            UI.dp(58), UI.dp(58), Gravity.CENTER,
        ))
        body.addView(micCircle)
        body.addView(UI.gap(this, 22))

        statusText = UI.text(this, "点击下方按钮开始识别", 12.5f, C.MUTED).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
        }
        body.addView(statusText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        body.addView(UI.gap(this, 18))
        startButton = UI.text(this, "开始识别", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = UI.rippleBg(C.RED, 25, 0x33FFFFFF)
            setPadding(UI.dp(30), 0, UI.dp(30), 0)
            isClickable = true
            setOnClickListener { onStartClicked() }
            layoutParams = LinearLayout.LayoutParams(UI.dp(178), UI.dp(50))
        }
        body.addView(startButton)
        body.addView(UI.gap(this, 24))
        resultHost = UI.column(this)
        body.addView(resultHost)
        scroll.addView(body)
        root.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        setupWebView(root)
    }

    private fun setupWebView(root: FrameLayout) {
        val wv = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            alpha = 0.01f
            layoutParams = FrameLayout.LayoutParams(1, 1)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    engineReady = true
                    if (pendingStart) {
                        pendingStart = false
                        beginRecognition()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(
                    consoleMessage: android.webkit.ConsoleMessage?,
                ): Boolean = true
            }
            addJavascriptInterface(Bridge(), "LyraRecognition")
            loadUrl("file:///android_asset/recognize/recognize.html")
        }
        webView = wv
        root.addView(wv)
    }

    private fun onStartClicked() {
        if (busy) {
            stopPulse()
            capturing.set(false)
            statusText.text = "已停止，点按钮重新识别"
            startButton.text = "重新识别"
            busy = false
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 901)
            return
        }
        beginRecognition()
    }

    private fun beginRecognition() {
        if (busy) return
        if (!engineReady) {
            pendingStart = true
            statusText.text = "正在加载识别引擎…"
            return
        }
        busy = true
        startButton.text = "正在识别…"
        resultHost.removeAllViews()
        startPulse()
        statusText.text = "正在聆听…请把手机靠近音乐"
        Thread {
            val captured = capturePcm()
            if (!capturing.get() && captured == null) return@Thread
            if (captured == null) {
                runOnUiThread {
                    busy = false
                    startButton.text = "重新识别"
                    stopPulse()
                    statusText.text = "无法读取麦克风，请检查录音权限"
                }
                return@Thread
            }
            val (pcm, rate) = captured
            capturedSeconds = 3
            var energy = 0.0
            for (v in pcm) energy += v.toDouble() * v
            val rms = kotlin.math.sqrt(energy / pcm.size.coerceAtLeast(1)) / 32768.0
            if (rms < 0.0015) {
                runOnUiThread {
                    busy = false
                    startButton.text = "重新识别"
                    stopPulse()
                    statusText.text = "没有听到足够声音，请靠近音源再试"
                }
                return@Thread
            }
            val bytes = ByteArray(pcm.size * 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            runOnUiThread {
                statusText.text = "正在生成指纹并匹配…"
                webView?.evaluateJavascript("generateFromPcm('$b64', $rate, $capturedSeconds)", null)
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun capturePcm(): Pair<ShortArray, Int>? {
        capturing.set(true)
        for (rate in intArrayOf(8000, 16000, 44100)) {
            var recorder: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (min <= 0) continue
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, rate * 2),
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) continue
                val total = rate * 5
                val buffer = ShortArray(total)
                var offset = 0
                recorder.startRecording()
                while (offset < total && capturing.get()) {
                    val n = recorder.read(buffer, offset, total - offset)
                    if (n <= 0) break
                    offset += n
                }
                if (!capturing.get()) return null
                recorder.stop()
                val need = rate * 3
                if (offset >= need) {
                    // 从录到的 5 秒里挑能量最高的 3 秒，避免开头静音影响指纹
                    var bestStart = 0
                    var bestEnergy = -1.0
                    var start = 0
                    while (start + need <= offset) {
                        var e = 0.0
                        for (i in start until start + need) e += buffer[i].toDouble() * buffer[i]
                        if (e > bestEnergy) {
                            bestEnergy = e
                            bestStart = start
                        }
                        start += rate / 2
                    }
                    return buffer.copyOfRange(bestStart, bestStart + need) to rate
                }
            } catch (_: Exception) {
            } finally {
                runCatching { recorder?.release() }
            }
        }
        return null
    }

    private fun startPulse() {
        stopPulse()
        pulse = ObjectAnimator.ofPropertyValuesHolder(
            micCircle,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.10f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.10f),
        ).apply {
            duration = 720L
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            start()
        }
    }

    private fun stopPulse() {
        pulse?.cancel()
        pulse = null
        micCircle.scaleX = 1f
        micCircle.scaleY = 1f
    }

    private fun handleFingerprint(fingerprint: String) {
        if (isFinishing) return
        statusText.text = "正在匹配歌曲…"
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.recognize(fingerprint, capturedSeconds) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                busy = false
                startButton.text = "重新识别"
                stopPulse()
                result.onSuccess { songs ->
                    if (songs.isEmpty()) {
                        statusText.text = "没有识别到歌曲，换个环境再试一次"
                        Haptics.warn()
                    } else {
                        Haptics.success()
                        statusText.text = "识别到 ${songs.size} 个结果"
                        renderResults(songs)
                    }
                }.onFailure {
                    statusText.text = it.message ?: "识别失败，请检查网络"
                    Haptics.warn()
                }
            }
        }
    }

    private fun renderResults(songs: List<Song>) {
        resultHost.removeAllViews()
        resultHost.addView(UI.text(this, "识别结果", 15f, C.TEXT, true).apply {
            setPadding(0, 0, 0, UI.dp(8))
        })
        songs.take(5).forEach { song ->
            val row = UI.row(this).apply {
                background = UI.rippleBg(Color.WHITE, 16, 0x10111111)
                elevation = UI.dp(1).toFloat()
                setPadding(UI.dp(8), UI.dp(8), UI.dp(10), UI.dp(8))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    PlayerController.playQueue(listOf(song), 0)
                    startActivity(Intent(this@RecognizeActivity, PlayerActivity::class.java))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = UI.dp(8) }
            }
            row.addView(CoverView(this).apply {
                setRadiusDp(10)
                load(song.cover)
                layoutParams = LinearLayout.LayoutParams(UI.dp(58), UI.dp(58)).apply {
                    rightMargin = UI.dp(12)
                }
            })
            val texts = UI.column(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(UI.text(this, song.name, 14f, C.TEXT, true, maxLines = 2))
            texts.addView(UI.text(this, song.artists + if (song.album.isNotBlank()) " · ${song.album}" else "", 10.5f, C.MUTED, maxLines = 1).apply {
                setPadding(0, UI.dp(4), 0, 0)
            })
            row.addView(texts)
            row.addView(UI.icon(this, Icon.PLAY, C.RED, 22))
            resultHost.addView(row)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 901) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                beginRecognition()
            } else {
                statusText.text = "需要麦克风权限才能听歌识曲"
            }
        }
    }

    override fun onDestroy() {
        capturing.set(false)
        stopPulse()
        webView?.let {
            it.removeJavascriptInterface("LyraRecognition")
            it.loadUrl("about:blank")
            it.destroy()
        }
        webView = null
        super.onDestroy()
    }

    inner class Bridge {
        @JavascriptInterface
        fun onStatus(message: String) {
            runOnUiThread {
                if (!isFinishing) statusText.text = message
            }
        }

        @JavascriptInterface
        fun onFingerprint(fingerprint: String) {
            runOnUiThread { this@RecognizeActivity.handleFingerprint(fingerprint) }
        }

        @JavascriptInterface
        fun onError(message: String) {
            runOnUiThread {
                busy = false
                startButton.text = "重新识别"
                stopPulse()
                statusText.text = if (message.isBlank()) "识别引擎出错" else message
            }
        }
    }
}
