package io.github.mangi.eta.ui.layout

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * 键盘是否处于展开状态。
 *
 * Android 10 的 adjustResize 会直接压缩窗口，因此无法用"可见区域差值"判断键盘；
 * 这里改用容器高度相对历史峰值的收缩量：只有键盘这类大块遮挡才会让窗口明显变矮。
 */
val LocalKeyboardVisible = compositionLocalOf { false }

@Composable
fun KeyboardVisibilityProvider(content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        content()
        return
    }
    val containerHeightPx = LocalWindowInfo.current.containerSize.height
    var peakHeightPx by remember { mutableIntStateOf(containerHeightPx) }
    if (containerHeightPx > peakHeightPx) peakHeightPx = containerHeightPx
    val visible = peakHeightPx - containerHeightPx > KEYBOARD_MIN_SHRINK_PX
    CompositionLocalProvider(LocalKeyboardVisible provides visible, content = content)
}

/** 低于该收缩量视为系统栏变化等常规波动，不当作键盘。 */
private const val KEYBOARD_MIN_SHRINK_PX = 120
