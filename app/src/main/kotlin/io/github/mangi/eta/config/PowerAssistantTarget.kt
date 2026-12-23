package io.github.mangi.eta.config

internal enum class PowerAssistantTarget(
    val persistedValue: String,
) {
    ETA("eta"),
    GEMINI("gemini"),
    OEM("oem"),
    ;

    companion object {
        fun resolve(
            persistedValue: String?,
            legacyPowerKeyTakeover: Boolean,
        ): PowerAssistantTarget = entries.firstOrNull {
            it.persistedValue == persistedValue
        } ?: if (legacyPowerKeyTakeover) {
            GEMINI
        } else {
            // 一加 7 Pro / 氢OS 移植版默认由 Eta 接管系统助手，避免手势仍落到小布。
            ETA
        }
    }
}
