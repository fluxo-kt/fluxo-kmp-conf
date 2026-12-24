package fluxo.util

import kotlin.test.Test
import kotlin.test.assertEquals

class ReadableByteSizeTest {

    @Test
    fun picksTheUnitTheRoundedValueFits() {
        val expected = mapOf(
            0L to "0 B",
            1023L to "1023 B",
            -1023L to "-1023 B",
            1024L to "1.0 KB",
            -1728L to "-1.7 KB",
            110_592L to "108.0 KB",
            // Neighbours around the point where one decimal would print "1024.0 KB".
            1_048_524L to "1023.9 KB",
            1_048_525L to "1.0 MB",
            7_077_888L to "6.8 MB",
            28_991_029_248L to "27.0 GB",
            1_855_425_871_872L to "1.7 TB",
            Long.MAX_VALUE to "8.0 EB",
            Long.MIN_VALUE to "-8.0 EB",
        )
        assertEquals(expected, expected.mapValues { (bytes, _) -> readableByteSize(bytes) })
    }
}
