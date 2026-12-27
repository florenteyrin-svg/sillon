package app.sillon.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Songs whose end can be moved WHILE they play, without the sound stopping: the DJ mix leaves a song before its end,
 * and is often ready only once the song has started. The end is [Extras.DJ_CUT] of the item (µs in the file): replacing
 * the item by one with another end changes the length of the song in the player, nothing else.
 *
 * The files come by blocks of about 0.1 s: [CutSink] then cuts the sound itself at the exact sample.
 */
@UnstableApi
private class Cut {
    @Volatile var us = C.TIME_END_OF_SOURCE
    @Volatile var mixable = false
    @Volatile var late = 0 // samples the decoder adds before the song, that the player does not know of
    val id = "cut:" + count.incrementAndGet()

    fun set(item: MediaItem) {
        val v = item.mediaMetadata.extras?.getLong(Extras.DJ_CUT) ?: 0L
        us = if (v > 0) v else C.TIME_END_OF_SOURCE
        mixable = item.mediaMetadata.extras?.getBoolean(Extras.MIXABLE) == true
    }

    companion object {
        private val count = AtomicInteger()
        /** By the id given to the sound of each song, which follows it down to the sink. */
        val known = ConcurrentHashMap<String, Cut>()
    }
}

/** Every song of the player goes through a [CutSource]. */
@UnstableApi
class CutFactory(private val inner: MediaSource.Factory) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider) = apply { inner.setDrmSessionManagerProvider(p) }
    override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy) = apply { inner.setLoadErrorHandlingPolicy(p) }
    override fun getSupportedTypes(): IntArray = inner.supportedTypes
    override fun createMediaSource(item: MediaItem): MediaSource = CutSource(inner.createMediaSource(item), item)
}

@UnstableApi
private class CutSource(child: MediaSource, item: MediaItem) : WrappingMediaSource(child) {
    private val cut = Cut().apply { set(item) }
    private var whole: Timeline? = null

    override fun prepareSourceInternal() {
        Cut.known[cut.id] = cut
        super.prepareSourceInternal()
    }

    override fun releaseSourceInternal() {
        super.releaseSourceInternal()
        whole = null
        Cut.known.remove(cut.id)
    }

    override fun updateMediaItem(mediaItem: MediaItem) {
        val before = cut.us
        cut.set(mediaItem)
        super.updateMediaItem(mediaItem)
        if (before != cut.us) whole?.let { refreshSourceInfo(CutTimeline(it, cut.us, mediaItem)) }
    }

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        whole = newTimeline
        refreshSourceInfo(CutTimeline(newTimeline, cut.us, mediaItem))
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        CutPeriod(super.createPeriod(id, allocator, startPositionUs), cut)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as CutPeriod).inner)
}

@UnstableApi
private class CutTimeline(whole: Timeline, private val end: Long, private val item: MediaItem) : ForwardingTimeline(whole) {
    private fun shorter(us: Long) = if (end == C.TIME_END_OF_SOURCE || us != C.TIME_UNSET && us <= end) us else end

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
        super.getWindow(windowIndex, window, defaultPositionProjectionUs).also { it.durationUs = shorter(it.durationUs); it.mediaItem = item }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
        super.getPeriod(periodIndex, period, setIds).also { it.durationUs = shorter(it.durationUs) }
}

/** Says that the song is over at the cut (a little after: the sink does the exact part). */
@UnstableApi
private class CutPeriod(val inner: MediaPeriod, private val cut: Cut) : MediaPeriod, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null
    private var streams = arrayOfNulls<Stream>(0)

    private val end: Long get() = cut.us.let { if (it == C.TIME_END_OF_SOURCE) it else it + ROOM }
    private fun past(us: Long) = us == C.TIME_END_OF_SOURCE || end != C.TIME_END_OF_SOURCE && us >= end

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) { this.callback = callback; inner.prepare(this, positionUs) }
    override fun onPrepared(mediaPeriod: MediaPeriod) { callback?.onPrepared(this) }
    override fun onContinueLoadingRequested(source: MediaPeriod) { callback?.onContinueLoadingRequested(this) }
    override fun maybeThrowPrepareError() = inner.maybeThrowPrepareError()
    override fun getTrackGroups(): TrackGroupArray = inner.trackGroups
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = inner.discardBuffer(positionUs, toKeyframe)
    override fun reevaluateBuffer(positionUs: Long) = inner.reevaluateBuffer(positionUs)
    override fun readDiscontinuity(): Long = inner.readDiscontinuity()
    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = inner.continueLoading(loadingInfo)
    override fun isLoading(): Boolean = inner.isLoading
    override fun getBufferedPositionUs(): Long = inner.bufferedPositionUs.let { if (past(it)) C.TIME_END_OF_SOURCE else it }
    override fun getNextLoadPositionUs(): Long = inner.nextLoadPositionUs.let { if (past(it)) C.TIME_END_OF_SOURCE else it }
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = inner.getAdjustedSeekPositionUs(positionUs, seekParameters)

    override fun seekToUs(positionUs: Long): Long {
        streams.forEach { it?.over = false }
        return inner.seekToUs(positionUs)
    }

    override fun selectTracks(selections: Array<ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray, streams: Array<SampleStream?>,
                              streamResetFlags: BooleanArray, positionUs: Long): Long {
        val children = Array(streams.size) { (streams[it] as Stream?)?.child }
        val at = inner.selectTracks(selections, mayRetainStreamFlags, children, streamResetFlags, positionUs)
        for (i in streams.indices) {
            val c = children[i]
            if (c == null) streams[i] = null
            else if ((streams[i] as Stream?)?.child !== c) streams[i] = Stream(c)
        }
        this.streams = Array(streams.size) { streams[it] as Stream? }
        return at
    }

    private inner class Stream(val child: SampleStream) : SampleStream {
        var over = false

        override fun isReady() = over || child.isReady
        override fun maybeThrowError() = child.maybeThrowError()
        override fun skipData(positionUs: Long) = child.skipData(positionUs)

        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            if (over) { buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM); return C.RESULT_BUFFER_READ }
            val loaded = bufferedPositionUs
            val r = child.readData(formatHolder, buffer, readFlags)
            if (r == C.RESULT_FORMAT_READ) {
                cut.late = formatHolder.format.let { if (CutRenderers.together && it?.sampleMimeType == MimeTypes.AUDIO_MPEG && it.encoderDelay > 0) 529 else 0 }
                formatHolder.format = formatHolder.format?.buildUpon()?.setId(cut.id)?.build()
                return r
            }
            if (end != C.TIME_END_OF_SOURCE && (r == C.RESULT_BUFFER_READ && !buffer.isEndOfStream && buffer.timeUs >= end ||
                    r == C.RESULT_NOTHING_READ && loaded == C.TIME_END_OF_SOURCE)) {
                buffer.clear()
                buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                over = true
                return C.RESULT_BUFFER_READ
            }
            return r
        }
    }

    private companion object { const val ROOM = 200_000L }
}

/** The last step before the phone's sound: what is past the cut of a song is left out, to the sample. */
@UnstableApi
class CutSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private var cut: Cut? = null
    private var rate = 0
    private var frame = 0
    private var delayUs = 0L
    private var offsetUs = 0L
    private var held: ByteBuffer? = null // refused by the sink, given again: already cut

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val c = inputFormat.id?.let { Cut.known[it] }
        val pcm = inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW
        cut = c.takeIf { pcm }
        rate = inputFormat.sampleRate
        frame = if (pcm) Util.getPcmFrameSize(inputFormat.pcmEncoding, inputFormat.channelCount) else 0
        // An MP3 or AAC starts with a silence the player takes away: its times are late by as much
        delayUs = if (rate > 0) (inputFormat.encoderDelay + (cut?.late ?: 0)) * 1_000_000L / rate else 0L
        // The silence at its end would be taken from the end of the cut song. A few ms, when it is not cut in the end
        val f = if (cut?.mixable == true && inputFormat.encoderPadding > 0) inputFormat.buildUpon().setEncoderPadding(0).build() else inputFormat
        lastId = inputFormat.id; android.util.Log.i("DJT", "CONFIG pcm ${inputFormat.pcmEncoding} rate $rate delay ${inputFormat.encoderDelay} pad ${inputFormat.encoderPadding} id ${inputFormat.id} file $n at ${out?.channel?.position()} cut ${cut?.us}")
        super.configure(f, specifiedBufferSize, outputChannels)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val end = cut?.us ?: C.TIME_END_OF_SOURCE
        if (held !== buffer && end != C.TIME_END_OF_SOURCE && frame > 0) {
            val left = Math.round((end + delayUs - (presentationTimeUs - offsetUs)) * rate / 1e6)
            if (left <= 0) return true
            if (left < buffer.remaining() / frame) buffer.limit(buffer.position() + left.toInt() * frame)
        }
        if (held !== buffer) rec(buffer.duplicate())
        val done = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        held = if (done) null else buffer
        return done
    }

    private var out: java.io.FileOutputStream? = null
    private var n = 0
    private var lastId: String? = null
    private fun rec(b: ByteBuffer) {
        if (out == null) { n++; out = java.io.FileOutputStream("/data/data/app.sillon/files/pcm-%03d".format(n)); android.util.Log.i("DJT", "PCM $n rate $rate frame $frame $lastId") }
        val a = ByteArray(b.remaining()); b.get(a); out!!.write(a)
    }
    override fun handleDiscontinuity() { android.util.Log.i("DJT", "SINK discontinuity"); super.handleDiscontinuity() }
    override fun flush() { android.util.Log.i("DJT", "FLUSH"); out?.close(); out = null; held = null; super.flush() }
    override fun reset() { held = null; super.reset() }
}

/**
 * The usual decoders, into a [CutSink]. Going from the phone's decoder to FFmpeg's stops the sound for a tenth of a second:
 * when the phone cannot read ALAC, FFmpeg reads all the usual formats, as the songs of a mix (FLAC) often follow an ALAC one.
 */
@UnstableApi
class CutRenderers(context: Context) : DefaultRenderersFactory(context) {
    init {
        val usual = MediaCodecSelector.DEFAULT
        val alone = runCatching { usual.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false).isEmpty() }.getOrDefault(false) &&
            listOf(MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_FLAC).all { FfmpegLibrary.supportsFormat(it) }
        together = alone
        if (alone) setMediaCodecSelector { mime, secure, tunneling ->
            if (mime in TOGETHER && FfmpegLibrary.supportsFormat(mime)) emptyList() else usual.getDecoderInfos(mime, secure, tunneling)
        }
    }

    companion object {
        private val TOGETHER = setOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_AAC)
        /** FFmpeg reads everything (its MP3 decoder is 529 samples late, the usual figure). */
        @Volatile var together = false
            private set
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)?.let { CutSink(it) }
}
