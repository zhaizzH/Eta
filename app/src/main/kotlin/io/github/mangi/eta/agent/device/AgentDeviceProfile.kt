package io.github.mangi.eta.agent.device

import android.os.Build

/**
 * 进程生命周期内完全恒定的通用设备基础画像（仅读取标准 `android.os.Build` 公开字段）。
 *
 * 只保留机型、Android 版本与芯片等恒定事实，避免击穿系统提示词 KV Cache；
 * 其他细节由模型按需通过工具或 Android Shell 查询。
 */
internal data class AgentDeviceProfile(
    val brand: String,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val socModel: String = "",
) {
    fun formatSummary(): String = buildList {
        deviceDisplayName().takeIf { it.isNotBlank() }?.let(::add)
        if (androidRelease.isNotBlank() || sdkInt > 0) {
            val releasePart = androidRelease.trim().ifEmpty { "?" }
            val sdkPart = if (sdkInt > 0) " (API $sdkInt)" else ""
            add("Android $releasePart$sdkPart")
        }
        socModel.trim().takeIf { it.isNotEmpty() }?.let { add("SoC $it") }
    }.joinToString(" | ")

    private fun deviceDisplayName(): String {
        val cleanModel = model.trim()
        val cleanBrand = brand.trim().ifEmpty { manufacturer.trim() }
        return when {
            cleanModel.isEmpty() -> cleanBrand
            cleanBrand.isEmpty() -> cleanModel
            cleanModel.startsWith(cleanBrand, ignoreCase = true) -> cleanModel
            else -> "$cleanBrand $cleanModel"
        }
    }

    companion object {
        fun current(): AgentDeviceProfile = AgentDeviceProfile(
            brand = Build.BRAND.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            socModel = readSocModel(),
        )

        /**
         * SoC 型号名。[Build.SOC_MODEL] 自 API 31 才存在，低版本直接用该字段会抛
         * [NoSuchFieldError]；此时退回 [Build.HARDWARE]，它在所有版本上都有值。
         */
        private fun readSocModel(): String {
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MODEL
            } else {
                Build.HARDWARE
            }
            return raw.orEmpty().takeUnless { it.equals("unknown", ignoreCase = true) }.orEmpty()
        }
    }
}
