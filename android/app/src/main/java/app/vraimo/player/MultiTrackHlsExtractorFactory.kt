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
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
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
    private val subtitleParserFactory = DefaultSubtitleParserFactory()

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
        return UnknownLengthChunkExtractor(BundledHlsMediaChunkExtractor(extractor, format, timestampAdjuster))
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format = fallback.getOutputTextFormat(sourceFormat)
}

/**
 * Outside HLS mode, TsExtractor reads a stream's duration by seeking to its end when the input's length is known,
 * which an HLS segment can't do. Hiding the length keeps it reading straight through.
 */
@OptIn(UnstableApi::class)
private class UnknownLengthChunkExtractor(private val inner: HlsMediaChunkExtractor) : HlsMediaChunkExtractor by inner {
    override fun read(extractorInput: ExtractorInput): Boolean =
        inner.read(object : ForwardingExtractorInput(extractorInput) {
            override fun getLength(): Long = C.LENGTH_UNSET.toLong()
        })
}
