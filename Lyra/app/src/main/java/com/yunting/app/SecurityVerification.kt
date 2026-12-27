package com.yunting.app

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import java.net.URLEncoder

/**
 * 网易云对登录/发验证码触发 -462 风控时，验证页只允许在官方网易云音乐 App 内打开。
 * 这里不强行用 WebView（会被拒绝），而是按官方验证页的逻辑唤起
 * orpheus://openurl?url=...，让用户在官方 App 完成滑块/短信验证后回到这里重试。
 */
object SecurityVerification {
    private var dialog: Dialog? = null
    private var pendingRetry: (() -> Unit)? = null

    /** 从官方 App 返回时自动重试 */
    fun onHostResumed() {
        val retry = pendingRetry ?: return
        pendingRetry = null
        runCatching { dialog?.dismiss() }
        retry()
    }

    fun dismiss() {
        runCatching { dialog?.dismiss() }
        dialog = null
    }

    fun show(activity: Activity, info: VerifyInfo, onRetry: () -> Unit) {
        if (activity.isFinishing || dialog?.isShowing == true) return
        val d = Dialog(activity)
        val root = UI.column(activity).apply {
            background = UI.round(Color.WHITE, 24)
            setPadding(UI.dp(22), UI.dp(20), UI.dp(22), UI.dp(18))
        }
        val iconBox = android.widget.FrameLayout(activity).apply {
            background = UI.round(C.RED_SOFT, 24)
            layoutParams = LinearLayout.LayoutParams(UI.dp(48), UI.dp(48))
        }
        iconBox.addView(UI.icon(activity, Icon.USER, C.RED, 24), android.widget.FrameLayout.LayoutParams(
            UI.dp(24), UI.dp(24), Gravity.CENTER,
        ))
        root.addView(iconBox)
        root.addView(UI.gap(activity, 14))
        root.addView(UI.text(activity, "需要安全验证", 20f, C.TEXT, true))
        root.addView(UI.gap(activity, 8))
        root.addView(UI.text(
            activity,
            "网易云要求在本机「网易云音乐 App」内完成滑块或短信验证。\n" +
                "点下方按钮跳转，验证完成后回到这里点「我已完成」即可。",
            12f,
            C.MUTED,
        ).apply { setLineSpacing(0f, 1.45f) })
        root.addView(UI.gap(activity, 18))

        val open = UI.button(activity, "打开网易云音乐验证", C.RED, Color.WHITE, 48, 14f, 24).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(48))
            setOnClickListener {
                Haptics.tap()
                if (openVerificationApp(activity, info)) {
                    pendingRetry = onRetry
                    UI.toast(activity, "验证完成后返回 Lyra 即可自动重试")
                }
            }
        }
        root.addView(open)
        root.addView(UI.gap(activity, 10))
        val done = UI.outlineButton(activity, "我已完成，重试", C.RED, 46, 13.5f).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(46))
            setOnClickListener {
                Haptics.success()
                pendingRetry = null
                d.dismiss()
                activity.window.decorView.postDelayed({
                    if (!activity.isFinishing) onRetry()
                }, 260)
            }
        }
        root.addView(done)
        root.addView(UI.gap(activity, 8))
        val cancel = UI.text(activity, "取消", 12.5f, C.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, UI.dp(8), 0, UI.dp(4))
            isClickable = true
            setOnClickListener {
                pendingRetry = null
                d.dismiss()
            }
        }
        root.addView(cancel)
        root.addView(UI.gap(activity, 4))
        root.addView(UI.text(activity, "如果没有安装网易云音乐，可以返回并使用扫码登录。", 10.5f, C.FAINT).apply {
            gravity = Gravity.CENTER
        })

        d.setContentView(root)
        d.setCanceledOnTouchOutside(false)
        d.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.35f)
            setGravity(Gravity.CENTER)
        }
        d.setOnDismissListener {
            if (dialog === d) dialog = null
        }
        dialog = d
        d.show()
        d.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.86f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun openVerificationApp(activity: Activity, info: VerifyInfo): Boolean {
        val encoded = URLEncoder.encode(info.url, "UTF-8").replace("+", "%20")
        val deepLink = "orpheus://openurl?url=$encoded"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            // 部分 ROM 不注册 orpheus scheme，退回让系统选择浏览器/官方 App。
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.url)))
                true
            } catch (_: Exception) {
                UI.toast(activity, "未找到网易云音乐 App，请使用扫码登录")
                false
            }
        } catch (_: Exception) {
            UI.toast(activity, "无法打开网易云音乐 App")
            false
        }
    }
}
