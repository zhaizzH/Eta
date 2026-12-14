package io.github.mangi.eta.agent.runtime.ipc

import android.os.Build
import android.os.Bundle
import android.os.Parcelable

/**
 * Bundle 类型化读取的兼容封装。
 *
 * `Bundle.getParcelable(key, Class)` 与 `getParcelableArrayList(key, Class)` 自 API 33 才存在，
 * 低版本调用会抛 [NoSuchMethodError]。这里在低版本回退到已废弃的无类型重载并自行做类型校验。
 */
internal object BundleCompat {

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    fun <T : Parcelable> parcelable(bundle: Bundle, key: String, clazz: Class<T>): T? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return bundle.getParcelable(key, clazz)
        }
        return (bundle.getParcelable(key) as? T)?.takeIf { clazz.isInstance(it) }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    fun <T : Parcelable> parcelableArrayList(
        bundle: Bundle,
        key: String,
        clazz: Class<T>,
    ): ArrayList<T>? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return bundle.getParcelableArrayList(key, clazz)
        }
        val raw = bundle.getParcelableArrayList<Parcelable>(key) ?: return null
        if (raw.any { !clazz.isInstance(it) }) return null
        return ArrayList(raw.map { clazz.cast(it)!! })
    }
}
