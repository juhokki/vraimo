package app.vraimo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.BundledHlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor

/**
 * Reads every subtitle track of the server's MPEG-TS segments (spec CHD-15).
 *
 * ExoPlayer's HLS extractor runs its TS reader in HLS mode, which keeps only one stream per stream type. All DVB
 * subtitle streams share a type, so only the first language would reach the player. Here TS segments are read
 * in single-PMT mode, which keeps them all, so the player can switch between them without the server restarting
 * the stream. Subtitles are parsed during extraction, as ExoPlayer does by default for HLS. Other segment formats
 * use ExoPlayer's default factory.
 */
@OptIn(UnstableApi::class)
class MultiTrackHlsExtractorFactory : HlsExtractorFactory {
    private val fallback = DefaultHlsExtractorFactory()
    private val subtitleParserFactory = DvbHeaderSubtitleParserFactory()

    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        if (uri.lastPathSegment?.endsWith(".ts") != true) {
            return fallback.createExtractor(uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId)
        }
        // Closed captions only as the playlist declares them (none for our streams), instead of an empty CEA-608 track.
        val payloadReaders = DefaultTsPayloadReaderFactory(
            DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS,
            muxedCaptionFormats ?: emptyList(),
        )
        val extractor = TsExtractor(
            TsExtractor.MODE_SINGLE_PMT,
            /* extractorFlags = */ 0,
            subtitleParserFactory,
            timestampAdjuster,
            payloadReaders,
            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
        )
        return SegmentChunkExtractor(BundledHlsMediaChunkExtractor(extractor, format, timestampAdjuster))
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = fallback.getOutputTextFormat(sourceFormat)
}

/**
 * Makes segments readable outside HLS mode:
 * - TsExtractor reads a stream's duration by seeking to its end when the input's length is known, which an HLS
 *   segment can't do. Hiding the length keeps it reading straight through.
 * - It drops a packet whose continuity counter repeats its stream's previous one. Each segment starts its counters
 *   again, so now and then a segment's first packet of a stream would go: a subtitle, or the start of a keyframe.
 *   The packets are numbered on across segments instead.
 */
@OptIn(UnstableApi::class)
private class SegmentChunkExtractor(private val inner: HlsMediaChunkExtractor) : HlsMediaChunkExtractor by inner {
    /** Last counter given per PID. This extractor is reused for the segments that follow each other. */
    private val counters = IntArray(PID_COUNT)
    private var pid = 0

    override fun read(extractorInput: ExtractorInput): Boolean =
        inner.read(object : ForwardingExtractorInput(extractorInput) {
            override fun getLength(): Long = C.LENGTH_UNSET.toLong()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                // The server's segments are whole TS packets from their first byte.
                val at = (position % TS_PACKET_SIZE).toInt()
                val read = super.read(buffer, offset, length)
                if (read > 0) renumber(buffer, offset, read, at)
                return read
            }
        })

    /** Numbers the packets in [count] bytes of [data] from [offset], which start [at] bytes into a packet. */
    private fun renumber(data: ByteArray, offset: Int, count: Int, at: Int) {
        var packet = -at
        while (packet < count) {
            // A packet's header may be split between two reads.
            if (packet + 1 in 0 until count) pid = (data[offset + packet + 1].toInt() and 0x1F) shl 8
            if (packet + 2 in 0 until count) pid = (pid and 0x1F00) or (data[offset + packet + 2].toInt() and 0xFF)
            if (packet + 3 in 0 until count) {
                val flags = data[offset + packet + 3].toInt()
                // Only packets with a payload count.
                if (flags and 0x10 != 0) {
                    counters[pid] = (counters[pid] + 1) and 0xF
                    data[offset + packet + 3] = ((flags and 0xF0) or counters[pid]).toByte()
                }
            }
            packet += TS_PACKET_SIZE
        }
    }

    private companion object {
        const val TS_PACKET_SIZE = TsExtractor.TS_PACKET_SIZE
        const val PID_COUNT = 0x2000
    }
}
