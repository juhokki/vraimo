package app.vraimo.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/**
 * ExoPlayer's subtitle parsers, with DVB subtitles that carry their header (`20 00`) more than once made readable
 * (spec CHD-15). Every ffmpeg copy of such a packet adds one more header, and providers send them already doubled.
 * ExoPlayer skips one header and finds no subtitle after it. The packets show the current line again right after
 * clearing it, so the line would disappear early.
 */
@OptIn(UnstableApi::class)
class DvbHeaderSubtitleParserFactory : SubtitleParser.Factory {
    private val inner = DefaultSubtitleParserFactory()

    override fun supportsFormat(format: Format) = inner.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format) = inner.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        val parser = inner.create(format)
        return if (format.sampleMimeType == MimeTypes.APPLICATION_DVBSUBS) DvbHeaderParser(parser) else parser
    }
}

@OptIn(UnstableApi::class)
private class DvbHeaderParser(private val inner: SubtitleParser) : SubtitleParser by inner {
    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        // The first header is already gone here. Segments start with 0x0F, so this never skips subtitle data.
        var start = offset
        val end = offset + length
        while (start + 1 < end && data[start] == 0x20.toByte() && data[start + 1] == 0x00.toByte()) start += 2
        // ExoPlayer's DVB parser takes the offset for bits, not bytes: only data from 0 is read right.
        val subtitle = if (start == 0) data else data.copyOfRange(start, end)
        inner.parse(subtitle, 0, end - start, outputOptions, output)
    }
}
