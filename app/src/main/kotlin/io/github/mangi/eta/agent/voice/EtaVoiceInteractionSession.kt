package io.github.mangi.eta.agent.voice

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.graphics.Bitmap
import android.service.voice.VoiceInteractionSession
import android.view.View
import io.github.mangi.eta.agent.runtime.ipc.BundleCompat
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.PlatformCompat

/**
 * 系统数字助理的入口桥接。
 *
 * 系统会为本类创建 TYPE_VOICE_INTERACTION 窗口，但 Eta 的实际界面由自己的
 * TYPE_APPLICATION_OVERLAY 窗口承载，避免把厂商助手动画和输入层级绑定到系统会话窗口。
 */
internal class EtaVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
    private var screenContext: EtaAssistantScreenContext? = null
    private var shown = false
    private var coalescedShow = false
    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_HIDE_FOR_FOREGROUND_OPERATION) {
                hide()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        setUiEnabled(false)
        PlatformCompat.registerReceiver(
            context = context,
            receiver = controlReceiver,
            filter = IntentFilter(ACTION_HIDE_FOR_FOREGROUND_OPERATION),
            permission = null,
            scheduler = null,
            exported = false,
        )
    }

    override fun onCreateContentView(): View = View(context)

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // 浮窗仍处于刚唤起的初始空闲态时合并重复唤醒，保留初次截取的底层界面上下文与截图。
        if (EtaAssistantOverlayService.hasFreshVisibleEntry()) {
            coalescedShow = true
            return
        }
        coalescedShow = false
        shown = false
        screenContext = EtaAssistantScreenContexts.begin(
            showFlags,
            args?.let {
                BundleCompat.parcelableArrayList(it, KEY_FOREGROUND_ACTIVITIES, ComponentName::class.java)
            }.orEmpty(),
        )
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        shown = true
        if (coalescedShow) return
        AndroidAgentLogger.info("Eta assist session shown, handing entry to overlay")
        EtaAssistantOverlayService.show(context, screenContext?.id)
    }

    override fun onHandleAssist(state: AssistState) {
        if (coalescedShow) return
        screenContext?.acceptAssist(context.applicationContext, state)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (coalescedShow) {
            screenshot?.recycle()
            return
        }
        val capture = screenContext
        if (capture == null) screenshot?.recycle() else capture.acceptScreenshot(screenshot)
    }

    override fun onHide() {
        coalescedShow = false
        // 系统在手势结束等场景会紧接 onShow 就隐藏会话；此时快照已经交给浮窗，
        // 关掉它会让浮窗读不到唤醒时的界面内容，因此由浮窗负责释放。
        if (!shown) EtaAssistantScreenContexts.release(screenContext?.id)
        screenContext = null
        shown = false
        AndroidAgentLogger.info("Eta assist session hidden")
        super.onHide()
    }

    override fun onBackPressed() {
        AndroidAgentLogger.info("Eta assist session back pressed, closing overlay")
        EtaAssistantOverlayService.dismiss(context)
        hide()
    }

    override fun onCloseSystemDialogs() {
        // 系统关闭自己的对话框（HOME、手势结束、SystemUI 隐藏会话）也会走到这里，
        // 它不代表用户要关掉 Eta 浮窗；唤醒宽限期内的这次回调必须忽略。
        if (EtaAssistantOverlayService.closeSystemDialogsDismissesEntry()) {
            AndroidAgentLogger.info("Eta assist close-system-dialogs dismissed overlay")
            EtaAssistantOverlayService.dismiss(context)
        } else {
            AndroidAgentLogger.info("Eta assist close-system-dialogs kept overlay")
        }
        hide()
    }

    override fun onDestroy() {
        coalescedShow = false
        // 浮窗拥有独立生命周期；系统会话重建不代表用户关闭了助理。
        if (!shown) EtaAssistantScreenContexts.release(screenContext?.id)
        screenContext = null
        context.unregisterReceiver(controlReceiver)
        AndroidAgentLogger.info(
            "Eta assist session destroyed, overlayVisible=${EtaAssistantOverlayService.hasVisibleEntry()}",
        )
        super.onDestroy()
    }

    internal companion object {
        private const val ACTION_HIDE_FOR_FOREGROUND_OPERATION =
            "io.github.mangi.eta.agent.voice.HIDE_FOR_FOREGROUND_OPERATION"

        fun requestHideForForegroundOperation(context: Context) {
            context.sendBroadcast(
                Intent(ACTION_HIDE_FOR_FOREGROUND_OPERATION)
                    .setPackage(context.packageName),
            )
        }
    }
}
