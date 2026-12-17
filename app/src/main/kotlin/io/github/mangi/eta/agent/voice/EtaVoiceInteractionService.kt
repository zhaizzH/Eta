package io.github.mangi.eta.agent.voice

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AssistantContextFlags
import io.github.mangi.eta.core.safeLogType

class EtaVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        activeService = this
        if (Build.VERSION.SDK_INT >= 37) {
            setInvocationEffectEnabled(true)
        }
    }

    override fun onShutdown() {
        if (activeService === this) activeService = null
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        startActivity(
            Intent(this, EtaVoiceAssistActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun showEtaSession() {
        showSession(Bundle(), AssistantContextFlags.forSdk(Build.VERSION.SDK_INT))
    }

    companion object {
        @Volatile
        private var activeService: EtaVoiceInteractionService? = null

        /**
         * 请求系统会话；失败时返回 false，由调用方直接拉起浮窗。
         *
         * 系统只在 Eta 是当前活动助理时才接受 showSession，服务未就绪或绑定失效都会抛异常。
         * 这里不能让它冒到 Activity 的 onCreate，否则入口只剩一次闪屏。
         */
        internal fun requestSession(): Boolean {
            val service = activeService ?: run {
                AndroidAgentLogger.info("Eta assist session unavailable: service not ready")
                return false
            }
            return runCatching {
                service.showEtaSession()
                true
            }.getOrElse { throwable ->
                AndroidAgentLogger.warnThrottled("eta_assist_session_failed") {
                    "Eta assistant session request failed, type=${throwable.safeLogType()}"
                }
                false
            }
        }
    }
}

class EtaVoiceAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!EtaVoiceInteractionService.requestSession()) {
            AndroidAgentLogger.info("Eta assist entry via overlay fallback")
            if (!EtaAssistantOverlayService.show(this, null)) {
                AndroidAgentLogger.warn("Eta assist entry overlay fallback did not start")
            }
        } else {
            AndroidAgentLogger.info("Eta assist entry via system session")
        }
        finish()
    }
}
