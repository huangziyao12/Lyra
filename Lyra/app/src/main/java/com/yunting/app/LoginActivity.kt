package com.yunting.app

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

class LoginActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var qrKey: String = ""
    private var polling = false
    private var pollInFlight = false
    private var qrMode = true
    private var emailMode = false
    private var captchaMode = true
    private var loggingIn = false
    private var smsCountdown = 0
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT

    private lateinit var qrTab: TextView
    private lateinit var phoneTab: TextView
    private lateinit var qrForm: LinearLayout
    private lateinit var phoneForm: LinearLayout
    private lateinit var qrImage: ImageView
    private lateinit var qrStatus: TextView
    private lateinit var qrRefresh: TextView
    private lateinit var loginButton: TextView
    private lateinit var errorText: TextView
    private lateinit var accountInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var accountLabel: TextView
    private lateinit var emailToggle: TextView
    private lateinit var modeRow: LinearLayout
    private lateinit var captchaModeButton: TextView
    private lateinit var passwordModeButton: TextView
    private lateinit var codeLabel: TextView
    private lateinit var codeRow: LinearLayout
    private lateinit var pwdLabel: TextView
    private lateinit var pwdRow: LinearLayout
    private lateinit var sendCodeButton: TextView

    private val smsTicker = object : Runnable {
        override fun run() {
            if (smsCountdown <= 0) {
                updateSendCode()
                return
            }
            smsCountdown--
            updateSendCode()
            if (smsCountdown > 0) handler.postDelayed(this, 1000L)
        }
    }

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            pollOnce()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        buildUi()
        showTab(true)
        startQr()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        SecurityVerification.onHostResumed()
        if (qrMode && qrKey.isNotBlank() && !polling) startPolling()
    }

    override fun onPause() {
        super.onPause()
        polling = false
        handler.removeCallbacks(pollTask)
    }

    override fun onDestroy() {
        polling = false
        handler.removeCallbacksAndMessages(null)
        SecurityVerification.dismiss()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        finish()
    }

    private fun buildUi() {
        val root = UI.column(this).apply { setBackgroundColor(C.BG) }
        root.addView(topBar(this, "登录", { finish() }))
        val scroll = ScrollView(this)
        val land = UI.isLandscape(this)
        val sidePad = if (land) {
            maxOf(UI.dp(24), (resources.displayMetrics.widthPixels - UI.dp(560)) / 2)
        } else UI.dp(24)
        val body = UI.column(this).apply {
            setPadding(sidePad, UI.dp(8), sidePad, UI.dp(28))
        }
        body.addView(UI.text(this, "登录网易云", 26f, C.TEXT, true))
        body.addView(UI.gap(this, 6))
        body.addView(UI.text(this, "同步歌单、收藏与会员音质", 12.5f, C.MUTED))
        body.addView(UI.gap(this, 22))

        val tabs = UI.row(this).apply {
            background = UI.round(C.SURFACE_2, 22)
            setPadding(UI.dp(4), UI.dp(4), UI.dp(4), UI.dp(4))
        }
        qrTab = tabText("扫码登录")
        phoneTab = tabText("账号登录")
        tabs.addView(qrTab, LinearLayout.LayoutParams(0, UI.dp(38), 1f))
        tabs.addView(phoneTab, LinearLayout.LayoutParams(0, UI.dp(38), 1f))
        qrTab.setOnClickListener {
            Haptics.tap()
            showTab(true)
        }
        phoneTab.setOnClickListener {
            Haptics.tap()
            showTab(false)
        }
        body.addView(tabs)
        body.addView(UI.gap(this, 22))

        // 扫码
        qrForm = UI.column(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val qrBox = FrameLayout(this).apply {
            background = UI.round(C.SURFACE, 20)
            setPadding(UI.dp(12), UI.dp(12), UI.dp(12), UI.dp(12))
            elevation = UI.dp(2).toFloat()
            layoutParams = LinearLayout.LayoutParams(UI.dp(252), UI.dp(252))
        }
        qrImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        qrBox.addView(qrImage)
        qrForm.addView(qrBox)
        qrForm.addView(UI.gap(this, 14))
        qrStatus = UI.text(this, "正在生成二维码…", 13f, C.MUTED).apply {
            gravity = Gravity.CENTER
        }
        qrForm.addView(qrStatus)
        qrForm.addView(UI.gap(this, 8))
        qrRefresh = UI.text(this, "刷新二维码", 12.5f, C.RED, true).apply {
            gravity = Gravity.CENTER
            setPadding(UI.dp(12), UI.dp(8), UI.dp(12), UI.dp(8))
            isClickable = true
            visibility = View.GONE
            setOnClickListener {
                Haptics.tap()
                startQr()
            }
        }
        qrForm.addView(qrRefresh)
        qrForm.addView(UI.gap(this, 16))
        qrForm.addView(UI.text(this, "打开网易云音乐 App，点右上角「扫一扫」\n扫码后在手机上确认登录", 11.5f, C.FAINT).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.45f)
        })
        body.addView(qrForm)

        // 账号（验证码 / 密码 / 邮箱）
        phoneForm = UI.column(this).apply { visibility = View.GONE }
        accountLabel = UI.text(this, "手机号", 12f, C.MUTED, true)
        phoneForm.addView(accountLabel)
        phoneForm.addView(UI.gap(this, 7))
        val phoneRow = UI.row(this).apply {
            background = UI.strokeRound(C.SURFACE, 14, 1, C.LINE)
            setPadding(UI.dp(14), 0, UI.dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(50))
        }
        accountInput = EditText(this).apply {
            hint = "请输入手机号"
            textSize = 14f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(11))
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        phoneRow.addView(accountInput)
        phoneForm.addView(phoneRow)
        phoneForm.addView(UI.gap(this, 12))

        modeRow = UI.row(this).apply {
            background = UI.round(C.SURFACE_2, 17)
            setPadding(UI.dp(3), UI.dp(3), UI.dp(3), UI.dp(3))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(36))
        }
        captchaModeButton = UI.text(this, "验证码登录", 12f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = UI.round(C.SURFACE, 14)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                captchaMode = true
                applyLoginMode()
            }
        }
        passwordModeButton = UI.text(this, "密码登录", 12f, C.MUTED, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                captchaMode = false
                applyLoginMode()
            }
        }
        modeRow.addView(captchaModeButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        modeRow.addView(passwordModeButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        phoneForm.addView(modeRow)
        phoneForm.addView(UI.gap(this, 12))

        codeLabel = UI.text(this, "短信验证码", 12f, C.MUTED, true)
        phoneForm.addView(codeLabel)
        phoneForm.addView(UI.gap(this, 7))
        codeRow = UI.row(this).apply {
            background = UI.strokeRound(C.SURFACE, 14, 1, C.LINE)
            setPadding(UI.dp(14), 0, UI.dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(50))
        }
        codeInput = EditText(this).apply {
            hint = "请输入验证码"
            textSize = 14f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(6))
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    doLogin()
                    true
                } else false
            }
        }
        codeRow.addView(codeInput)
        sendCodeButton = UI.text(this, "获取验证码", 12f, C.RED, true).apply {
            gravity = Gravity.CENTER
            background = UI.rippleBg(C.RED_SOFT, 14, 0x22EC4141)
            setPadding(UI.dp(12), 0, UI.dp(12), 0)
            minWidth = UI.dp(96)
            layoutParams = LinearLayout.LayoutParams(UI.dp(102), UI.dp(36))
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                requestSmsCode()
            }
        }
        codeRow.addView(sendCodeButton)
        phoneForm.addView(codeRow)

        pwdLabel = UI.text(this, "密码", 12f, C.MUTED, true)
        phoneForm.addView(pwdLabel)
        phoneForm.addView(UI.gap(this, 7))
        pwdRow = UI.row(this).apply {
            background = UI.strokeRound(C.SURFACE, 14, 1, C.LINE)
            setPadding(UI.dp(14), 0, UI.dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(50))
        }
        passwordInput = EditText(this).apply {
            hint = "请输入密码"
            textSize = 14f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    doLogin()
                    true
                } else false
            }
        }
        pwdRow.addView(passwordInput)
        val showPwd = UI.text(this, "显示", 12f, C.MUTED).apply {
            setPadding(UI.dp(10), UI.dp(8), UI.dp(4), UI.dp(8))
            isClickable = true
            setOnClickListener {
                Haptics.tick()
                if (passwordInput.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD != 0) {
                    passwordInput.inputType =
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    text = "隐藏"
                } else {
                    passwordInput.inputType =
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    text = "显示"
                }
                passwordInput.setSelection(passwordInput.text.length)
            }
        }
        pwdRow.addView(showPwd)
        phoneForm.addView(pwdRow)

        phoneForm.addView(UI.gap(this, 8))
        errorText = UI.text(this, "", 12f, C.RED).apply {
            visibility = View.GONE
            setLineSpacing(0f, 1.25f)
        }
        phoneForm.addView(errorText)
        phoneForm.addView(UI.gap(this, 10))
        loginButton = UI.button(this, "登录", C.RED, Color.WHITE, 48, 15f, 24).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(48))
            setOnClickListener {
                Haptics.tap()
                doLogin()
            }
        }
        phoneForm.addView(loginButton)
        phoneForm.addView(UI.gap(this, 8))
        emailToggle = UI.text(this, "使用邮箱登录", 12f, C.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, UI.dp(8), 0, UI.dp(8))
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                toggleEmail()
            }
        }
        phoneForm.addView(emailToggle)
        phoneForm.addView(UI.gap(this, 4))
        phoneForm.addView(UI.text(this, "验证码与密码只用于本次登录，不会保存在本机。", 10.5f, C.FAINT).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
        })
        body.addView(phoneForm)
        applyLoginMode()

        body.addView(UI.gap(this, 22))
        body.addView(UI.text(this, "登录即表示同意网易云音乐用户协议与隐私政策", 10f, C.FAINT).apply {
            gravity = Gravity.CENTER
        })
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun tabText(label: String): TextView = UI.text(this, label, 13f, C.MUTED, true).apply {
        gravity = Gravity.CENTER
        isClickable = true
    }

    private fun applyLoginMode() {
        if (!::modeRow.isInitialized) return
        val email = emailMode
        modeRow.visibility = if (email) View.GONE else View.VISIBLE
        accountLabel.text = if (email) "邮箱" else "手机号"
        accountInput.hint = if (email) "请输入网易云邮箱" else "请输入手机号"
        accountInput.inputType = if (email) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        } else {
            InputType.TYPE_CLASS_NUMBER
        }
        accountInput.filters = if (email) {
            arrayOf()
        } else {
            arrayOf(InputFilter.LengthFilter(11))
        }
        val useCode = !email && captchaMode
        codeLabel.visibility = if (useCode) View.VISIBLE else View.GONE
        codeRow.visibility = if (useCode) View.VISIBLE else View.GONE
        pwdLabel.visibility = if (useCode) View.GONE else View.VISIBLE
        pwdRow.visibility = if (useCode) View.GONE else View.VISIBLE
        emailToggle.text = if (email) "使用手机号登录" else "使用邮箱登录"
        captchaModeButton.background =
            if (!email && captchaMode) UI.round(C.SURFACE, 14) else null
        captchaModeButton.setTextColor(if (!email && captchaMode) C.TEXT else C.MUTED)
        passwordModeButton.background =
            if (!email && !captchaMode) UI.round(C.SURFACE, 14) else null
        passwordModeButton.setTextColor(if (!email && !captchaMode) C.TEXT else C.MUTED)
        loginButton.text = when {
            email -> "邮箱登录"
            captchaMode -> "验证码登录"
            else -> "密码登录"
        }
        errorText.visibility = View.GONE
    }

    private fun requestSmsCode() {
        if (smsCountdown > 0) return
        val phone = accountInput.text.toString().trim()
        if (!phone.matches(Regex("^1\\d{10}$"))) {
            Haptics.warn()
            showError("请输入正确的 11 位手机号")
            return
        }
        sendCodeButton.isEnabled = false
        sendCodeButton.alpha = 0.55f
        sendCodeButton.text = "发送中…"
        errorText.visibility = View.GONE
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.sendSmsCode(phone) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                result.onSuccess {
                    Haptics.success()
                    smsCountdown = 60
                    updateSendCode()
                    handler.removeCallbacks(smsTicker)
                    handler.postDelayed(smsTicker, 1000L)
                    codeInput.requestFocus()
                    UI.toast(this, "验证码已发送，请查收短信")
                }.onFailure { e ->
                    Haptics.warn()
                    sendCodeButton.isEnabled = true
                    sendCodeButton.alpha = 1f
                    sendCodeButton.text = "获取验证码"
                    val verify = (e as? ApiException)?.verify
                    if (verify != null) {
                        SecurityVerification.show(this, verify) { requestSmsCode() }
                    } else {
                        showError(e.message ?: "验证码发送失败")
                    }
                }
            }
        }
    }

    private fun updateSendCode() {
        if (smsCountdown > 0) {
            sendCodeButton.isEnabled = false
            sendCodeButton.alpha = 0.55f
            sendCodeButton.text = "${smsCountdown}s 后重发"
        } else {
            sendCodeButton.isEnabled = true
            sendCodeButton.alpha = 1f
            sendCodeButton.text = "获取验证码"
        }
    }

    private fun showTab(qr: Boolean) {
        qrMode = qr
        if (qr) {
            qrTab.background = UI.round(C.SURFACE, 18)
            qrTab.setTextColor(C.TEXT)
            phoneTab.background = null
            phoneTab.setTextColor(C.MUTED)
            qrForm.visibility = View.VISIBLE
            phoneForm.visibility = View.GONE
            hideKeyboard()
            if (qrKey.isNotBlank()) startPolling()
        } else {
            phoneTab.background = UI.round(C.SURFACE, 18)
            phoneTab.setTextColor(C.TEXT)
            qrTab.background = null
            qrTab.setTextColor(C.MUTED)
            phoneForm.visibility = View.VISIBLE
            qrForm.visibility = View.GONE
            polling = false
            handler.removeCallbacks(pollTask)
        }
    }

    private fun startQr() {
        polling = false
        handler.removeCallbacks(pollTask)
        qrKey = ""
        qrRefresh.visibility = View.GONE
        qrImage.setImageDrawable(null)
        qrStatus.text = "正在生成二维码…"
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.qrCreate() }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                result.onSuccess { key ->
                    qrKey = key
                    qrImage.setImageBitmap(makeQr("https://music.163.com/login?codekey=$key"))
                    qrStatus.text = "等待扫码"
                    if (qrMode) startPolling()
                }.onFailure { e ->
                    qrStatus.text = e.message ?: "二维码生成失败"
                    qrRefresh.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun makeQr(content: String): Bitmap {
        val size = 720
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                pixels[y * size + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, size, 0, 0, size, size)
        }
    }

    private fun startPolling() {
        if (polling || qrKey.isBlank()) return
        polling = true
        handler.postDelayed(pollTask, 1200)
    }

    private fun pollOnce() {
        if (pollInFlight) {
            if (polling) handler.postDelayed(pollTask, 1200)
            return
        }
        val key = qrKey
        if (key.isBlank()) return
        pollInFlight = true
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.qrPoll(key) }
            runOnUiThread {
                pollInFlight = false
                if (isFinishing) return@runOnUiThread
                result.onSuccess { code ->
                    when (code) {
                        800 -> {
                            polling = false
                            qrStatus.text = "二维码已过期"
                            qrRefresh.visibility = View.VISIBLE
                        }
                        802 -> {
                            Haptics.tick()
                            qrStatus.text = "已扫码，请在手机上确认"
                            if (polling) handler.postDelayed(pollTask, 1200)
                        }
                        803 -> {
                            polling = false
                            qrStatus.text = "登录成功"
                            finishLogin()
                        }
                        else -> {
                            qrStatus.text = "等待扫码"
                            if (polling) handler.postDelayed(pollTask, 1600)
                        }
                    }
                }.onFailure { e ->
                    qrStatus.text = e.message ?: "网络异常，重试中…"
                    if (polling) handler.postDelayed(pollTask, 2200)
                }
            }
        }
    }

    private fun finishLogin() {
        NeteaseApi.executor.execute {
            val profile = runCatching { NeteaseApi.account().profile }.getOrNull()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (!Store.isLoggedIn) {
                    qrStatus.text = "登录未完成，请刷新二维码重试"
                    qrRefresh.visibility = View.VISIBLE
                    return@runOnUiThread
                }
                if (profile != null) Store.saveProfile(profile)
                Haptics.success()
                UI.toast(this, "登录成功")
                setResult(RESULT_OK, Intent())
                finish()
            }
        }
    }

    private fun doLogin() {
        if (loggingIn) return
        val account = accountInput.text.toString().trim()
        val password = passwordInput.text.toString()
        val code = codeInput.text.toString().trim()
        if (account.isBlank()) {
            showError(if (emailMode) "请输入邮箱" else "请输入手机号")
            return
        }
        if (!emailMode && !account.matches(Regex("^1\\d{10}$"))) {
            showError("请输入正确的 11 位手机号")
            return
        }
        if (!emailMode && captchaMode) {
            if (code.length !in 4..6) {
                showError("请输入短信验证码")
                return
            }
        } else if (password.isBlank()) {
            showError("请输入密码")
            return
        }
        hideKeyboard()
        loggingIn = true
        loginButton.text = "登录中…"
        loginButton.alpha = 0.6f
        errorText.visibility = View.GONE
        NeteaseApi.executor.execute {
            val result = runCatching {
                when {
                    emailMode -> NeteaseApi.loginEmail(account, password)
                    captchaMode -> NeteaseApi.loginCellphoneCaptcha(account, code)
                    else -> NeteaseApi.loginCellphone(account, password)
                }
                val profile = runCatching { NeteaseApi.account().profile }.getOrNull()
                if (profile != null) Store.saveProfile(profile)
            }
            runOnUiThread {
                loggingIn = false
                if (isFinishing) return@runOnUiThread
                loginButton.text = "登录"
                loginButton.alpha = 1f
                result.onSuccess {
                    if (!Store.isLoggedIn) {
                        showError("登录未完成，请稍后重试")
                        return@onSuccess
                    }
                    Haptics.success()
                    UI.toast(this, "登录成功")
                    setResult(RESULT_OK, Intent())
                    finish()
                }.onFailure { e ->
                    Haptics.warn()
                    val verify = (e as? ApiException)?.verify
                    if (verify != null) {
                        SecurityVerification.show(this, verify) { doLogin() }
                    } else {
                        showError(e.message ?: "登录失败，请检查账号密码")
                    }
                }
            }
        }
    }

    private fun toggleEmail() {
        emailMode = !emailMode
        captchaMode = !emailMode
        accountInput.text.clear()
        passwordInput.text.clear()
        codeInput.text.clear()
        applyLoginMode()
    }

    private fun showError(message: String) {
        errorText.text = message
        errorText.visibility = View.VISIBLE
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(currentFocus?.windowToken, 0)
        currentFocus?.clearFocus()
    }
}
