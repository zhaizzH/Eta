package io.github.mangi.eta.ui.layout

import android.graphics.Rect
import android.os.Build
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView

/**
 * Android 10（API 29）下的输入法高度。
 *
 * `WindowInsets.ime` 自 API 30 才由系统分发；在更早的版本上它恒为 0，
 * 于是依赖它的输入栏会停留在屏幕底部并被键盘整块盖住。
 * 这里改用窗口可见区域与根视图高度的差值推算键盘高度。
 */
val LocalCompatImeBottomPx = compositionLocalOf { 0 }

/**
 * 在 API 30 以下测量键盘高度，并通过 [LocalCompatImeBottomPx] 提供给界面；
 * API 30 及以上不做额外处理，调用方继续使用系统 IME Insets。
 */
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
        // 键盘收起时被遮挡的高度来自导航栏，需要从键盘高度里扣掉。
        var baselineOccludedPx = 0
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            view.getWindowVisibleDisplayFrame(rect)
            val rootHeight = view.rootView.height
            if (rootHeight <= 0) return@OnGlobalLayoutListener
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
    androidx.compose.runtime.CompositionLocalProvider(
        LocalCompatImeBottomPx provides imeBottomPx,
        content = content,
    )
}
