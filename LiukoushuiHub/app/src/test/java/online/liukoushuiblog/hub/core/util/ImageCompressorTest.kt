package online.liukoushuiblog.hub.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageCompressorTest {

    @Test
    fun testCeilingConstants() {
        assertEquals(8 * 1024 * 1024L, ImageCompressor.MAX_RAW_IMAGE_SIZE_BYTES)
        assertEquals(2 * 1024 * 1024L, ImageCompressor.MAX_COMPRESSED_IMAGE_SIZE_BYTES)
    }

    @Test
    fun testCalculateSampleSizeThresholds() {
        val maxDim = 1920

        // 阈值恰好为 1920 * 2 = 3840：不超过 3840 时 sampleSize 应保持为 1
        assertEquals(1, ImageCompressor.calculateSampleSize(1920, 1080, maxDim))
        assertEquals(1, ImageCompressor.calculateSampleSize(3840, 2160, maxDim))
        assertEquals(1, ImageCompressor.calculateSampleSize(2160, 3840, maxDim))

        // 超过 3840 时进入下采样（2 的幂次）
        assertEquals(2, ImageCompressor.calculateSampleSize(3841, 2160, maxDim))
        assertEquals(2, ImageCompressor.calculateSampleSize(4000, 3000, maxDim))
        assertEquals(2, ImageCompressor.calculateSampleSize(7680, 4320, maxDim)) // 7680 / 2 = 3840 <= 3840
        assertEquals(2, ImageCompressor.calculateSampleSize(7681, 4320, maxDim)) // 7681 / 2 = 3840 <= 3840
        assertEquals(4, ImageCompressor.calculateSampleSize(7682, 4320, maxDim)) // 7682 / 2 = 3841 > 3840
        assertEquals(4, ImageCompressor.calculateSampleSize(8000, 6000, maxDim))

        assertEquals(8, ImageCompressor.calculateSampleSize(16000, 12000, maxDim))
    }
}
