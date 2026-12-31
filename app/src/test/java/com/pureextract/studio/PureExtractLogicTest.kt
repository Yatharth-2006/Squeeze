package com.pureextract.studio

import com.pureextract.studio.model.CompressionOptions
import com.pureextract.studio.model.DECIMAL_MB
import com.pureextract.studio.model.NamingStyle
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.PureExtractLogic.KeyframeMark
import com.pureextract.studio.model.ResolutionCap
import com.pureextract.studio.model.TargetPreset
import com.pureextract.studio.model.VideoCodecOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureExtractLogicTest {

    @Test
    fun sanitizeBaseName_stripsTraversalAndExtensions() {
        assertEquals("my_clip", PureExtractLogic.sanitizeBaseName("../../dir/my clip.mp4"))
        assertEquals("video", PureExtractLogic.sanitizeBaseName("..."))
        assertEquals("holiday_2026", PureExtractLogic.sanitizeBaseName("holiday..2026.MOV"))
    }

    @Test
    fun sanitizeFilename_preservesSafeExtensionAndBlocksPathSeparators() {
        assertEquals("clip_01.mp4", PureExtractLogic.sanitizeFilename("folder/clip 01.mp4"))
        assertEquals("audio.m4a", PureExtractLogic.sanitizeFilename("..\\..\\audio.m4a"))
        assertEquals("output.ogg", PureExtractLogic.sanitizeFilename("///", fallbackExt = "ogg"))
    }

    @Test
    fun makeSerialPartName_handlesAllStylesAndPadding() {
        assertEquals("01_trip.mp4", PureExtractLogic.makeSerialPartName("trip", 0, 5, NamingStyle.PREFIX))
        assertEquals("trip_05.mp4", PureExtractLogic.makeSerialPartName("trip", 4, 5, NamingStyle.SUFFIX))
        assertEquals("trip_part009_of_120.mp4", PureExtractLogic.makeSerialPartName("trip", 8, 120, NamingStyle.PART_OF))
    }

    @Test
    fun formatDecimalBytes_usesDecimalUnits() {
        assertEquals("0 B", PureExtractLogic.formatDecimalBytes(-5))
        assertEquals("999 B", PureExtractLogic.formatDecimalBytes(999))
        assertEquals("8.40 MB", PureExtractLogic.formatDecimalBytes(8_400_000L))
        assertEquals("125.0 MB", PureExtractLogic.formatDecimalBytes(125_000_000L))
        assertEquals("1.50 GB", PureExtractLogic.formatDecimalBytes(1_500_000_000L))
    }

    @Test
    fun formatTimeSec_formatsMinutesAndHours() {
        assertEquals("0:05", PureExtractLogic.formatTimeSec(5.2))
        assertEquals("12:34", PureExtractLogic.formatTimeSec(754.0))
        assertEquals("1:02:03", PureExtractLogic.formatTimeSec(3723.0))
    }

    @Test
    fun displayDimensions_swapsForQuarterTurns() {
        assertEquals(1080 to 1920, PureExtractLogic.computeDisplayDimensions(1920, 1080, 90))
        assertEquals(1080 to 1920, PureExtractLogic.computeDisplayDimensions(1920, 1080, 270))
        assertEquals(1920 to 1080, PureExtractLogic.computeDisplayDimensions(1920, 1080, 180))
        assertEquals(1920 to 1080, PureExtractLogic.computeDisplayDimensions(1920, 1080, 0))
    }

    @Test
    fun tighterRetryBitrate_usesTrimmedClipDuration() {
        val fullDurBps = PureExtractLogic.computeTighterRetryBitrate(
            actualBytes = 10_000_000L,
            targetCapBytes = 8_400_000L,
            usedVideoBps = 1_000_000,
            clipDurationSec = 60.0
        )
        val trimmedDurBps = PureExtractLogic.computeTighterRetryBitrate(
            actualBytes = 10_000_000L,
            targetCapBytes = 8_400_000L,
            usedVideoBps = 5_000_000,
            clipDurationSec = 10.0
        )
        assertTrue("Trimmed clip retry bitrate should be meaningfully higher than 60s division", trimmedDurBps > fullDurBps * 2)
    }

    @Test
    fun compressionPlan_respectsExplicitResolutionCapEvenWithAutoOptimize() {
        val plan = PureExtractLogic.computeCompressionPlan(
            srcSizeBytes = 200_000_000L,
            durationMs = 15_000L,
            width = 3840,
            height = 2160,
            rotationDegrees = 0,
            fps = 30f,
            audioBitrateBps = 128_000,
            hasAudio = true,
            options = CompressionOptions(
                preset = TargetPreset.CUSTOM,
                customMb = 20.0,
                codec = VideoCodecOption.H264,
                resolutionCap = ResolutionCap.P720,
                autoOptimize = true
            )
        )
        assertEquals(720, plan.targetHeight)
        assertEquals(1280, plan.targetWidth)
        assertTrue(plan.downscaled)
    }

    @Test
    fun compressionPlan_recommendsSplitWhenExtremelyTight() {
        val plan = PureExtractLogic.computeCompressionPlan(
            srcSizeBytes = 500_000_000L,
            durationMs = 600_000L,
            width = 1920,
            height = 1080,
            rotationDegrees = 0,
            fps = 30f,
            audioBitrateBps = 128_000,
            hasAudio = true,
            options = CompressionOptions(preset = TargetPreset.ANTIGRAVITY)
        )
        assertTrue(plan.recommendSplit)
        assertTrue(plan.suggestedSplitParts > 2)
    }

    @Test
    fun compressionPlan_handlesAlreadyFitsAndMutedAudio() {
        val plan = PureExtractLogic.computeCompressionPlan(
            srcSizeBytes = 4_000_000L,
            durationMs = 10_000L,
            width = 1280,
            height = 720,
            rotationDegrees = 0,
            fps = 30f,
            audioBitrateBps = 128_000,
            hasAudio = true,
            options = CompressionOptions(preset = TargetPreset.EMAIL, muteAudio = true)
        )
        assertEquals(0, plan.audioBps)
        assertFalse(plan.recommendSplit)
        assertTrue(plan.advisorMessage.contains("Already fits"))
    }

    @Test
    fun splitRanges_greedyAndBalancedCoverAllKeyframes() {
        val marks = listOf(
            KeyframeMark(0L, 0L),
            KeyframeMark(2_000_000L, 3_000_000L),
            KeyframeMark(4_000_000L, 6_000_000L),
            KeyframeMark(6_000_000L, 9_000_000L),
            KeyframeMark(8_000_000L, 12_000_000L)
        )
        val greedy = PureExtractLogic.buildGreedySplitRanges(marks, 15_000_000L, 7_000_000L)
        assertEquals(3, greedy.size)
        assertEquals(0, greedy.first().startIdx)
        assertEquals(marks.size, greedy.last().endIdx)

        val balanced = PureExtractLogic.buildBalancedSplitRanges(marks, 15_000_000L, 3)
        assertEquals(3, balanced.size)
        assertEquals(0, balanced.first().startIdx)
        assertEquals(marks.size, balanced.last().endIdx)

        val single = PureExtractLogic.buildGreedySplitRanges(listOf(KeyframeMark(0L, 0L)), 20 * DECIMAL_MB, 8 * DECIMAL_MB)
        assertEquals(1, single.size)
    }

    @Test
    fun adtsHeader_parsesAndEncodesCorrectly() {
        // AAC-LC (2), 48kHz (idx 3), stereo (2) -> 0x11, 0x90
        val cfg = PureExtractLogic.parseAacSpecificConfig(byteArrayOf(0x11, 0x90.toByte()))
        assertNotNull(cfg)
        assertEquals(Triple(2, 3, 2), cfg)
        assertEquals(48000, PureExtractLogic.aacSampleRateFromIndex(3))

        val hdr = PureExtractLogic.buildAdtsHeader(frameLength = 250, audioObjectType = 2, sampleRateIdx = 3, channelConfig = 2)
        assertEquals(7, hdr.size)
        assertEquals(0xFF.toByte(), hdr[0])
        assertEquals(0xF1.toByte(), hdr[1])
        val decodedLen = ((hdr[3].toInt() and 0x03) shl 11) or
            ((hdr[4].toInt() and 0xFF) shl 3) or
            ((hdr[5].toInt() and 0xE0) ushr 5)
        assertEquals(257, decodedLen)

        assertNull(PureExtractLogic.parseAacSpecificConfig(byteArrayOf(0x00)))
    }

    @Test
    fun wavHeader_hasValidRiffAndSizes() {
        val hdr = PureExtractLogic.buildWavHeader(pcmDataBytes = 96_000L, sampleRate = 48_000, channels = 2, bitsPerSample = 16)
        assertEquals(44, hdr.size)
        assertEquals("RIFF", String(hdr, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(hdr, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(hdr, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(hdr, 36, 4, Charsets.US_ASCII))
        val riffSize = java.nio.ByteBuffer.wrap(hdr, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val dataSize = java.nio.ByteBuffer.wrap(hdr, 40, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        assertEquals(96_036, riffSize)
        assertEquals(96_000, dataSize)
    }

    @Test
    fun ssimAndPsnr_identicalVsDegraded() {
        val w = 16
        val h = 16
        val orig = FloatArray(w * h) { (it % 255).toFloat() }
        val same = orig.copyOf()
        val noisy = FloatArray(w * h) { ((it % 255) + if (it % 2 == 0) 20 else -20).coerceIn(0, 255).toFloat() }

        val (ssimSame, psnrSame) = PureExtractLogic.computeSsimAndPsnr(orig, same, w, h)
        assertEquals(100.0, ssimSame, 0.01)
        assertEquals(60.0, psnrSame, 0.01)

        val (ssimNoisy, psnrNoisy) = PureExtractLogic.computeSsimAndPsnr(orig, noisy, w, h)
        assertTrue(ssimNoisy < 95.0 && ssimNoisy > 0.0)
        assertTrue(psnrNoisy < 30.0 && psnrNoisy > 10.0)
    }
}
