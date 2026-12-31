package com.pureextract.studio.engine

import android.media.MediaCodec
import android.media.MediaExtractor

/**
 * Translates MediaExtractor sample flags into MediaCodec.BufferInfo flags.
 * Notably prevents MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME (4) from colliding
 * with MediaCodec.BUFFER_FLAG_END_OF_STREAM (4).
 */
internal fun mapSampleFlagsToBufferFlags(sampleFlags: Int): Int {
    var out = 0
    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
        out = out or MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
        out = out or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
    }
    return out
}
