package io.github.mangi.eta.ui.layout

import android.graphics.Rect
import android.os.Build
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView

/**
 * Android 10（API 29）下键盘的实际高度。
 *
 * 该版本既不分发 `WindowInsets.ime`，也不会为 `adjustResize` 压缩窗口内容，
 * 底部控件必须按这个高度自行上移，否则会被键盘整块盖住。
 */
val LocalCompatImeBottomPx = compositionLocalOf { 0 }

@Composable
fun CompatImeInsetsProvider(content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        content()
        return
    }
    val view = LocalView.current
    var imeBottomPx by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        val rect = Rect()
        // 键盘收起时的遮挡来自导航栏，先取一次作为基线。
        var baselineOccludedPx = 0
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            view.getWindowVisibleDisplayFrame(rect)
            val rootHeight = view.rootView.height
            if (rootHeight <= 0 || rect.bottom <= 0) return@OnGlobalLayoutListener
            val occluded = (rootHeight - rect.bottom).coerceAtLeast(0)
            if (occluded < baselineOccludedPx) baselineOccludedPx = occluded
            val next = (occluded - baselineOccludedPx).coerceAtLeast(0)
            if (next != imeBottomPx) imeBottomPx = next
        }
        view.viewTreeObserver.addOnGlobalLayoutListener(listener)
        view.post {
            view.getWindowVisibleDisplayFrame(rect)
            baselineOccludedPx = (view.rootView.height - rect.bottom).coerceAtLeast(0)
        }
        onDispose { view.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    CompositionLocalProvider(LocalCompatImeBottomPx provides imeBottomPx, content = content)
}
