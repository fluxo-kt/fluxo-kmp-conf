package fluxo.util

import java.io.File
import java.util.Locale
import kotlin.math.abs
import org.jetbrains.annotations.Blocking

@Blocking
internal fun readableByteSize(file: File): String = try {
    readableByteSize(file.length())
} catch (_: Throwable) {
    "err size"
}

/**
 * Returns a human-readable file size (e.g., "1.2 MB") from a number of bytes.
 */
internal fun readableByteSize(bytes: Int) = readableByteSize(bytes.toLong())

/**
 * Returns a human-readable file size (e.g., "1.2 MB") from a number of bytes.
 */
@Suppress("MagicNumber")
internal fun readableByteSize(bytes: Long): String {
    //                   0:        0 B
    //                  27:       27 B
    //                 999:      999 B
    //                1000:     1000 B
    //                1023:     1023 B
    //                1024:     1.0 KB
    //                1728:     1.7 KB
    //              110592:   108.0 KB
    //             7077888:     6.8 MB
    //           452984832:   432.0 MB
    //         28991029248:    27.0 GB
    //       1855425871872:     1.7 TB
    // 9223372036854775807:     8.0 EB   (Long.MAX_VALUE)

    if (bytes in -1023..1023) {
        return "$bytes B"
    }
    var value = bytes / 1024.0
    var unit = 0
    // From 1023.95 on, one decimal rounds up to "1024.0", which reads better as "1.0" of the next.
    while (abs(value) >= 1023.95) {
        value /= 1024
        unit++
    }
    return "%.1f %cB".format(Locale.US, value, "KMGTPE"[unit])
}
