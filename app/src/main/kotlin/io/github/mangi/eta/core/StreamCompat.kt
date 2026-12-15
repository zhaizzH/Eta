package io.github.mangi.eta.core

import android.os.Build
import java.io.InputStream

/**
 * 流读取的 Android 10（API 29）兼容层。
 *
 * [InputStream.readNBytes] 是 Java 9 接口，Android 侧自 API 33 才提供；
 * 低版本调用会抛 [NoSuchMethodError]，这里用等价循环补齐。
 */
object StreamCompat {

    /** 最多读取 [size] 字节；流提前结束时返回实际读到的部分。 */
    fun readAtMost(input: InputStream, size: Int): ByteArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return input.readNBytes(size)
        }
        require(size >= 0) { "读取长度不能为负" }
        val buffer = ByteArray(size)
        var total = 0
        while (total < size) {
            val read = input.read(buffer, total, size - total)
            if (read < 0) break
            total += read
        }
        return if (total == size) buffer else buffer.copyOf(total)
    }

    /** 读取恰好 [size] 字节；不足时返回 null。 */
    fun readExactly(input: InputStream, size: Int): ByteArray? {
        val bytes = readAtMost(input, size)
        return bytes.takeIf { it.size == size }
    }
}
