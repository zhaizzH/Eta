package io.github.mangi.eta.agent.accessibility

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityRecord

/**
 * 无障碍接口的 Android 10（API 29）兼容层。
 *
 * 节点唯一 ID 与记录的来源节点都是 API 33 才补齐的接口，低版本调用会抛
 * [NoSuchMethodError]；低版本统一退化为空值，调用方本就按"无唯一 ID"处理。
 */
internal object AccessibilityCompat {

    fun uniqueId(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return node.uniqueId
    }

    fun uniqueIdOrEmpty(node: AccessibilityNodeInfo?): String = uniqueId(node).orEmpty()

    fun recordSource(record: AccessibilityRecord?): AccessibilityNodeInfo? {
        if (record == null) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return record.source
    }
}
