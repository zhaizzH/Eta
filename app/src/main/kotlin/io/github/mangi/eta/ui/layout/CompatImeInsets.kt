package io.github.mangi.eta.ui.layout

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Build
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import io.github.mangi.eta.core.AndroidAgentLogger

/**
 * Android 10（API 29）下键盘的实际高度。
 *
 * 该版本既不分发 `WindowInsets.ime`，也不会为 `adjustResize` 压缩窗口内容，只会把窗口
 * 平移焦点控件露出键盘。需要键盘避让的页面必须按这个高度自行让出空间，否则会被键盘盖住。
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
    val activity = remember(view) { view.context.findActivity() }
    LaunchedEffect(imeBottomPx, activity) {
        if (activity == null) return@LaunchedEffect
        // 键盘展开后先让内容按新内边距完成一帧布局，再让系统重新计算键盘平移量；
        // 否则系统仍按键盘弹出前的位置平移窗口，会把已经让出空间的输入栏整体顶高一段。
        withFrameNanos { }
        activity.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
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
            if (next != imeBottomPx) {
                imeBottomPx = next
                AndroidAgentLogger.debug {
                    "compat ime: occluded=$occluded baseline=$baselineOccludedPx " +
                        "root=$rootHeight ime=$next"
                }
            }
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

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
