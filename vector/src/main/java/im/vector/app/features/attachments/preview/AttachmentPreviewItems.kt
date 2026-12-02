/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.preview

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.ImageViewCompat
import com.airbnb.epoxy.EpoxyAttribute
import com.airbnb.epoxy.EpoxyModel
import com.airbnb.epoxy.EpoxyModelClass
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import com.github.penfeizhou.animation.FrameAnimationDrawable
import im.vector.app.R
import im.vector.app.core.epoxy.VectorEpoxyHolder
import im.vector.app.core.epoxy.VectorEpoxyModel
import im.vector.app.core.extensions.backgroundCompat
import im.vector.app.core.platform.CheckableImageView
import im.vector.app.features.themes.ThemeUtils
import im.vector.lib.attachmentviewer.AttachmentViewerActivity
import im.vector.lib.attachmentviewer.VideoForwardDrawable
import im.vector.lib.attachmentviewer.VideoLastFrame
import im.vector.lib.mediatranscode.AudioEditExporter
import im.vector.lib.mediatranscode.AudioWaveform
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.queryUriAndroid
import timber.log.Timber
import java.util.concurrent.Executors
import kotlin.math.min

/** How often a playing attachment reports its position, which the seek bar glides between. */
const val VIDEO_PROGRESS_INTERVAL_MS = 100

/** Turns the positions MediaPlayer reports into ones a progress bar can follow. */
object PlaybackPosition {

    private const val HOLD_MS = 1500

    /**
     * How far back the position may walk and still be a stall rather than a restart. An audio sink
     * spinning up (Bluetooth especially) walks it backwards briefly; steady playback never does.
     * Half the clip at most, or a short one's loop restart reads as a stall.
     */
    private fun regressionWindow(durationMs: Int) = if (durationMs > 0) min(HOLD_MS, durationMs / 2) else HOLD_MS

    /**
     * @param loopRestartMs where playback goes when it starts over — zero for a whole clip, the first
     * kept frame for a trimmed one.
     */
    fun smooth(rawMs: Int, lastMs: Int, durationMs: Int, playing: Boolean, loopRestartMs: Int = 0): Int {
        if (!playing || rawMs >= lastMs) return rawMs
        if (lastMs - rawMs <= regressionWindow(durationMs)) return lastMs
        // The clip looped, caught a tick late; reporting the start it went back to rather than that
        // tick's own offset restarts the bar at zero.
        return if (durationMs > 0) loopRestartMs else rawMs
    }
}

abstract class AttachmentPreviewItem<H : AttachmentPreviewItem.Holder>(@LayoutRes layoutId: Int) : VectorEpoxyModel<H>(layoutId) {

    abstract val attachment: ContentAttachmentData

    /**
     * Restored on every bind because holders are recycled and the generic-file branch changes it.
     * Null where the view manages its own scale type, as ZoomableImageView does.
     */
    protected open val defaultScaleType: ImageView.ScaleType? = null

    protected open fun onPreviewReady(uri: String) = Unit

    private fun notifyPreviewReady(holder: H) {
        val uri = attachment.queryUri
        holder.imageView.post {
            onPreviewReady(uri)
        }
    }

    override fun bind(holder: H) {
        super.bind(holder)
        defaultScaleType?.let { holder.imageView.scaleType = it }
        // The generic-file branch tints its glyph; a recycled holder must not tint real media.
        ImageViewCompat.setImageTintList(holder.imageView, null)
        when (attachment.type) {
            ContentAttachmentData.Type.VIDEO -> {
                // .frame(0) only does anything for video sources; .asBitmap() is required to
                // hand Glide that hint. The low-res thumbnail request paints first — a scaled
                // frame extract is much faster than the full-size one, which can take a second
                // of black screen on a large clip.
                val uri = attachment.queryUriAndroid
                // Only captured frames are ours to retain; Glide can recycle its own decoded posters.
                val currentPoster = holder.ownedVideoPoster?.takeIf { holder.imageView.tag == uri }
                        ?.toDrawable(holder.view.resources)
                holder.ownedVideoPoster = null
                holder.imageView.tag = uri
                Glide.with(holder.view.context)
                        .asBitmap()
                        .load(uri)
                        .apply(RequestOptions().frame(0).disallowHardwareConfig())
                        .placeholder(currentPoster)
                        .listener(object : RequestListener<Bitmap> {
                            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>, isFirstResource: Boolean): Boolean {
                                bindFileCard(holder)
                                return true
                            }

                            override fun onResourceReady(resource: Bitmap, model: Any, target: Target<Bitmap>?,
                                                         dataSource: DataSource, isFirstResource: Boolean): Boolean {
                                notifyPreviewReady(holder)
                                return false
                            }
                        })
                        .thumbnail(
                                Glide.with(holder.view.context)
                                        .asBitmap()
                                        .load(uri)
                                        .apply(RequestOptions().frame(0).override(240).disallowHardwareConfig())
                        )
                        .into(holder.imageView)
            }
            ContentAttachmentData.Type.IMAGE -> {
                // Plain URI load — our registered Uri -> ByteBuffer loader (see MyAppGlideModule)
                // feeds penfeizhou's animation decoder on Glide's background executor, so APNGs
                // and animated WebPs preview correctly without us reading the file on the main
                // thread.
                Glide.with(holder.view.context)
                        .load(attachment.queryUriAndroid)
                        .disallowHardwareConfig()
                        // Undecodable formats still need a file card so users can review the attachment.
                        .listener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                    e: GlideException?,
                                    model: Any?,
                                    target: Target<Drawable>,
                                    isFirstResource: Boolean
                            ): Boolean {
                                bindFileCard(holder)
                                return true
                            }

                            override fun onResourceReady(
                                    resource: Drawable,
                                    model: Any,
                                    target: Target<Drawable>?,
                                    dataSource: DataSource,
                                    isFirstResource: Boolean
                            ): Boolean {
                                notifyPreviewReady(holder)
                                return false
                            }
                        })
                        .into(holder.imageView)
            }
            ContentAttachmentData.Type.AUDIO, ContentAttachmentData.Type.VOICE_MESSAGE -> {
                bindAudioThumbnail(holder)
                notifyPreviewReady(holder)
            }
            else -> bindFileCard(holder)
        }
    }

    /** What an attachment with nothing to show for itself looks like. */
    private fun bindFileCard(holder: H) {
        notifyPreviewReady(holder)
        holder.imageView.setImageResource(R.drawable.ic_paperclip_card)
        ImageViewCompat.setImageTintList(holder.imageView, ColorStateList.valueOf(Color.WHITE))
        holder.imageView.scaleType = ImageView.ScaleType.FIT_CENTER
    }

    /** The file's own artwork where there is one, and a note where there is not. */
    private fun bindAudioThumbnail(holder: H) {
        val uri = attachment.queryUriAndroid
        val target = holder.imageView
        target.tag = uri
        val cached = AudioDetails.cached(uri)
        if (cached != null) {
            showAudioThumbnail(target, cached.art)
            return
        }
        showAudioThumbnail(target, null)
        val context = holder.view.context.applicationContext
        detailsLoader.execute {
            val details = AudioDetails.load(context, uri)
            target.post {
                // The card may have been recycled onto another attachment by now.
                if (target.tag == uri) showAudioThumbnail(target, details.art)
            }
        }
    }

    private fun showAudioThumbnail(target: ImageView, art: Bitmap?) {
        if (art == null) {
            target.scaleType = ImageView.ScaleType.FIT_CENTER
            target.setImageResource(R.drawable.ic_music_note)
        } else {
            target.scaleType = ImageView.ScaleType.CENTER_CROP
            target.setImageBitmap(art)
        }
    }

    abstract class Holder : VectorEpoxyHolder() {
        abstract val imageView: ImageView
        var ownedVideoPoster: Bitmap? = null
    }
}

@EpoxyModelClass
abstract class AttachmentMiniaturePreviewItem : AttachmentPreviewItem<AttachmentMiniaturePreviewItem.Holder>(R.layout.item_attachment_miniature_preview) {

    override val defaultScaleType = ImageView.ScaleType.CENTER_CROP

    @EpoxyAttribute override lateinit var attachment: ContentAttachmentData

    @EpoxyAttribute
    var clickListener: View.OnClickListener? = null

    @EpoxyAttribute
    var checked: Boolean = false

    @EpoxyAttribute
    var sentOriginal: Boolean = false

    override fun bind(holder: Holder) {
        super.bind(holder)
        holder.imageView.isChecked = checked
        // The image view's padding turns this fill into a border.
        val border = if (checked) {
            ThemeUtils.getColorFromContextTheme(holder.view.context, com.google.android.material.R.attr.colorAccent)
        } else {
            Color.TRANSPARENT
        }
        val pad = holder.imageView.paddingLeft
        holder.imageView.setBackgroundColor(border)
        holder.imageView.setPadding(pad, pad, pad, pad)
        holder.miniatureVideoIndicator.isVisible = attachment.type == ContentAttachmentData.Type.VIDEO
        holder.originalBadge.isVisible = sentOriginal
        holder.view.setOnClickListener(clickListener)
    }

    class Holder : AttachmentPreviewItem.Holder() {
        override val imageView: CheckableImageView
            get() = miniatureImageView
        private val miniatureImageView by bind<CheckableImageView>(R.id.attachmentMiniatureImageView)
        val miniatureVideoIndicator by bind<ImageView>(R.id.attachmentMiniatureVideoIndicator)
        val originalBadge by bind<TextView>(R.id.attachmentMiniatureOriginalBadge)
    }
}

@EpoxyModelClass
abstract class AttachmentBigPreviewItem : AttachmentPreviewItem<AttachmentBigPreviewItem.Holder>(R.layout.item_attachment_big_preview) {

    @EpoxyAttribute override lateinit var attachment: ContentAttachmentData

    /** Only the attachment the pager is settled on is allowed to hold a MediaPlayer. */
    @EpoxyAttribute var activePage: Boolean = false

    /** False while the hosting fragment is not resumed. */
    @EpoxyAttribute var playbackAllowed: Boolean = true

    @EpoxyAttribute var loopVideos: Boolean = false

    /** Landscape has no room for the inline cover art; the blurred backdrop still shows it. */
    @EpoxyAttribute var showInlineArt: Boolean = true

    @EpoxyAttribute var waveformHeightPx: Int = 0

    @EpoxyAttribute var frameRate: Int? = null

    /** The size the attachment will be sent at, when the sender has chosen one. */
    @EpoxyAttribute var targetSize: Pair<Int, Int>? = null

    @EpoxyAttribute(EpoxyAttribute.Option.DoNotHash) var playbackListener: VideoPlaybackListener? = null
    @EpoxyAttribute(EpoxyAttribute.Option.DoNotHash) var previewReadyListener: ((String) -> Unit)? = null

    override fun onPreviewReady(uri: String) {
        previewReadyListener?.invoke(uri)
    }

    override fun bind(holder: Holder) {
        super.bind(holder)
        applyOrientationSizing(holder)
        applyPlaybackState(holder)
    }

    override fun bind(holder: Holder, previouslyBoundModel: EpoxyModel<*>) {
        if ((previouslyBoundModel as? AttachmentBigPreviewItem)?.attachment?.queryUri == attachment.queryUri) {
            // Re-running super.bind() would restart the Glide load, flashing the thumbnail back
            // over video that is already playing.
            applyOrientationSizing(holder)
            applyPlaybackState(holder)
        } else {
            bind(holder)
        }
    }

    private fun applyOrientationSizing(holder: Holder) {
        holder.setInlineArtAllowed(showInlineArt)
        if (waveformHeightPx > 0) holder.setWaveformHeight(waveformHeightPx)
    }

    override fun unbind(holder: Holder) {
        // The fragment's controls must let go of a recycled holder, or they would drive whatever
        // attachment its views are rebound to next.
        holder.releasePlaybackControls(playbackListener)
        holder.release()
        holder.ownedVideoPoster = null
        holder.resetZoom()
        super.unbind(holder)
    }

    private fun applyPlaybackState(holder: Holder) {
        val isVideo = attachment.type == ContentAttachmentData.Type.VIDEO
        val isAudio = attachment.isAudioPreview()
        val playable = isVideo || isAudio
        // Before setVideo: a recycled holder still holding the controls would otherwise report the
        // position it is being reset to into a bar that another page owns by now.
        if (!playable) holder.setPlaybackListener(null)
        holder.setFrameRate(frameRate)
        holder.setTargetSize(targetSize)
        holder.setLooping(loopVideos)
        val durationMs = (attachment.duration ?: 0L).toInt()
        holder.setVideo(attachment.queryUriAndroid.takeIf { isVideo }, durationMs)
        holder.setAudio(attachment.queryUriAndroid.takeIf { isAudio }, durationMs, attachment.name)
        // A generic file's page is just its name; the paperclip stays down in the miniature strip.
        // Runs after setAudio, whose no-audio path decides the image's visibility for every other type.
        holder.setGenericFile((attachment.name ?: "").takeIf { attachment.type == ContentAttachmentData.Type.FILE })
        // Each surface owns its own zoom, so the still and the video never fight over the gesture.
        holder.setZoomEnabled(!isVideo)
        // Swiping away drops any zoom, so coming back lands at 1x.
        if (!activePage) holder.resetZoom()
        if (!playable) {
            if (activePage) playbackListener?.onVideoControlsAvailable(null)
            // Swiping to another attachment must not leave this one burning cycles off-screen.
            holder.setAnimatedImagePlaying(activePage && playbackAllowed)
            return
        }
        // Only whichever attachment is on show drives the controls under the send options, and only
        // it may claim them: a sibling binding afterwards would otherwise take them away again.
        holder.setPlaybackListener(playbackListener.takeIf { activePage })
        if (activePage) playbackListener?.onVideoControlsAvailable(holder)
        when {
            // A different attachment is on show now, so this one starts from the top next time.
            !activePage -> holder.release()
            !playbackAllowed -> holder.suspendPlayback()
            else -> holder.resumePlaybackIfNeeded()
        }
    }

    class Holder : AttachmentPreviewItem.Holder(), VideoPlaybackControls {
        override val imageView: ImageView
            get() = bigImageView
        private val bigImageView by bind<ZoomableImageView>(R.id.attachmentBigImageView)
        private val videoView by bind<ZoomableTextureView>(R.id.attachmentBigVideoView)
        private val seekRipple by bind<View>(R.id.attachmentBigSeekRipple)
        private val seekRippleDrawable by lazy { VideoForwardDrawable(view.context).also { seekRipple.backgroundCompat = it } }
        private val playPauseButton by bind<ImageView>(R.id.attachmentBigPlayPause)
        private val waveformView by bind<WaveformScrubView>(R.id.attachmentBigWaveform)
        private val audioNameView by bind<TextView>(R.id.attachmentBigAudioName)
        private val audioPanel by bind<View>(R.id.attachmentBigAudioPanel)
        private val audioArtistView by bind<TextView>(R.id.attachmentBigAudioArtist)
        private val audioArtView by bind<ImageView>(R.id.attachmentBigAudioArt)
        private val fileNameView by bind<TextView>(R.id.attachmentBigFileName)

        private var videoUri: Uri? = null
        private var audioUri: Uri? = null
        private var waveformUri: Uri? = null
        private var coverUri: Uri? = null
        private var fileName: String? = null
        private var scrubbing = false
        private var scrubResumePlaying = false
        private var mediaPlayer: MediaPlayer? = null
        private var surface: Surface? = null
        private var videoRenderer: VideoPreviewRenderer? = null
        private var fallbackSurface: Surface? = null
        private var isPrepared = false
        private var wantsPlayback = false
        private var waitingForFirstFrame = false
        private var videoWidth = 0
        private var videoHeight = 0
        private var listenerAttached = false
        private var inlineArtAllowed = true

        /** Leaving the app tears the surface down and with it the player; this is where it was. */
        private var resumePositionMs = 0
        private var resumeWasPlaying = false

        /** The attachment's own length, so the bar reads correctly before anything is prepared. */
        private var declaredDurationMs = 0
        private var lastReportedPositionMs = 0
        private var looping = false

        /** Timestamp of the final frame, probed in the background once the player is prepared. */
        @Volatile private var endFrameMs = -1

        private var listener: VideoPlaybackListener? = null
        private val ticker = Runnable { onTick() }

        private fun isVideoShowing() = videoUri != null && videoView.isVisible && videoView.alpha == 1f && !waitingForFirstFrame

        fun setGenericFile(name: String?) {
            fileNameView.isVisible = name != null
            if (name != null) {
                bigImageView.isVisible = false
                fileNameView.text = name
            }
        }

        fun resetZoom() {
            bigImageView.resetZoom()
            videoView.resetZoom()
        }

        /**
         * APNG, GIF and animated WebP all arrive as self-animating [Animatable] drawables, so pausing
         * is a matter of stopping the drawable rather than driving a player.
         */
        fun setAnimatedImagePlaying(playing: Boolean) {
            val drawable = bigImageView.drawable
            if (drawable is Animatable) {
                DebugLog.i { "UPLOADPREVIEW animation playback requested=$playing running=${drawable.isRunning} drawable=${drawable.javaClass.simpleName}" }
            }
            // penfeizhou's stop() rewinds to frame 0, so APNG/WebP have to pause instead. Glide's
            // GifDrawable has no pause and already holds its position on stop().
            if (drawable is FrameAnimationDrawable<*>) {
                when {
                    !playing -> if (drawable.isRunning) drawable.pause()
                    !drawable.isRunning -> drawable.start()
                    else -> drawable.resume()
                }
                return
            }
            val animatable = drawable as? Animatable ?: return
            if (playing == animatable.isRunning) return
            if (playing) animatable.start() else animatable.stop()
        }

        fun setFrameRate(fps: Int?) {
            if (bigImageView.frameRate == fps) return
            bigImageView.frameRate = fps
            videoRenderer?.setFrameRate(fps)
        }

        fun setTargetSize(size: Pair<Int, Int>?) {
            bigImageView.contentSizeOverride = size
            if (videoView.contentSizeOverride != size) videoRenderer?.setResolution(size)
            videoView.contentSizeOverride = size
        }

        fun setZoomEnabled(enabled: Boolean) {
            bigImageView.zoomEnabled = enabled
        }

        fun setLooping(value: Boolean) {
            looping = value
            runCatching { mediaPlayer?.isLooping = value }
        }

        fun setVideo(uri: Uri?, durationMs: Int) {
            if (videoUri != uri) {
                releasePlayer()
                videoUri = uri
                endFrameMs = -1
                resetToThumbnail()
            }
            declaredDurationMs = durationMs
            playPauseButton.isVisible = uri != null
            if (uri != null) {
                attachSurfaceListener()
                videoView.onDoubleTap = ::onDoubleTapSeek
                playPauseButton.setOnClickListener { togglePlayback() }
            } else {
                videoView.onDoubleTap = null
                playPauseButton.setOnClickListener(null)
            }
        }

        /** The sound has no picture, so its page is the waveform and the same centre button. */
        fun setAudio(uri: Uri?, durationMs: Int, name: String?) {
            if (audioUri != uri) {
                releasePlayer()
                audioUri = uri
                wantsPlayback = false
                resumePositionMs = 0
                resumeWasPlaying = false
                lastReportedPositionMs = 0
            }
            audioPanel.isVisible = uri != null
            // The screen behind holds the blurred cover; a black page would hide all of it.
            view.setBackgroundColor(if (uri == null) Color.BLACK else Color.TRANSPARENT)
            // Nothing to show behind a waveform: the icon the file branch puts up is not the page.
            // Nor over a playing video, which a rebind would otherwise cover for good.
            bigImageView.isVisible = uri == null && !isVideoShowing()
            if (uri == null) {
                view.setOnTouchListener(null)
                showDetails(null)
                return
            }
            declaredDurationMs = durationMs
            waveformView.durationMs = durationMs
            waveformView.onTap = { togglePlayback() }
            waveformView.onSeek = { positionMs, phase -> scrubTo(positionMs, phase) }
            // Sound has no centre button, and no band to hunt for either: the whole page is the
            // waveform's control surface, so a tap or a swipe anywhere reaches it.
            playPauseButton.isVisible = false
            view.setOnTouchListener { _, event -> forwardToWaveform(event) }
            fileName = name
            audioNameView.text = name
            loadWaveform(uri)
            loadDetails(uri)
        }

        /** Decoding the file for its peaks costs a pass over it, so each one is read once. */
        @SuppressLint("NewApi")
        private fun loadWaveform(uri: Uri) {
            if (waveformUri == uri) return
            waveformUri = uri
            waveformView.clear()
            WaveformCache.get(uri)?.let {
                waveformView.levels = it
                return
            }
            if (!AudioEditExporter.isSupported()) return
            val context = view.context.applicationContext
            waveformLoader.execute {
                WaveformCache.get(context, uri)?.let { kept ->
                    publishWaveform(uri, kept)
                    return@execute
                }
                // Partial reads land as they come, so a long file draws from its first seconds.
                val levels = AudioWaveform.extract(context, uri) { partial -> publishWaveform(uri, partial) }
                if (levels.isEmpty()) return@execute
                WaveformCache.put(context, uri, levels)
                publishWaveform(uri, levels)
            }
        }

        private fun publishWaveform(uri: Uri, levels: FloatArray) = waveformView.post {
            // The page may have been recycled onto another attachment by now.
            if (waveformUri != uri) return@post
            waveformView.levels = levels
            reportProgress()
        }

        override fun forwardScreenTouch(event: MotionEvent): Boolean {
            if (audioUri == null) return false
            val location = IntArray(2)
            waveformView.getLocationOnScreen(location)
            val copy = MotionEvent.obtain(event)
            copy.setLocation(event.rawX - location[0], event.rawY - location[1])
            val handled = waveformView.onTouchEvent(copy)
            copy.recycle()
            return handled
        }

        /** Anything the page did not otherwise use is handed to the waveform, in its own terms. */
        private fun forwardToWaveform(event: MotionEvent): Boolean {
            val copy = MotionEvent.obtain(event)
            copy.offsetLocation(-waveformView.left.toFloat(), -waveformView.top.toFloat())
            val handled = waveformView.onTouchEvent(copy)
            copy.recycle()
            return handled
        }

        /** What the file says it is, with a blown-up copy of its art behind the page. */
        private fun loadDetails(uri: Uri) {
            coverUri = uri
            val cached = AudioDetails.cached(uri)
            showDetails(cached)
            if (cached != null) return
            val context = view.context.applicationContext
            detailsLoader.execute {
                val details = AudioDetails.load(context, uri)
                audioArtView.post { if (coverUri == uri) showDetails(details) }
            }
        }

        private fun showDetails(details: AudioDetails.Details?) {
            audioNameView.text = details?.title ?: fileName
            audioArtistView.text = details?.credits
            audioArtistView.isVisible = details?.credits != null
            audioArtView.setImageDrawable(details?.art?.let { AudioDetails.roundedArt(view.context, it) })
            audioArtView.isVisible = details?.art != null && inlineArtAllowed
        }

        /**
         * Dragging the waveform. Playback is parked for the gesture and the file is only seeked on
         * release: seeking a running player at every touch move plays a burst of sound per seek,
         * which is both awful to listen to and enough work to stall the drag.
         */
        private fun scrubTo(positionMs: Int, phase: WaveformScrubView.SeekPhase) {
            if (phase == WaveformScrubView.SeekPhase.MOVING) {
                if (!scrubbing) {
                    scrubbing = true
                    scrubResumePlaying = mediaPlayer?.isPlayingSafe() == true
                    if (scrubResumePlaying) runCatching { mediaPlayer?.pause() }
                }
                resumePositionMs = positionMs
                lastReportedPositionMs = positionMs
                listener?.onVideoProgress(positionMs, durationMs(), false)
                return
            }
            scrubbing = false
            seekTo(positionMs)
            // A throw stopped by a touch leaves playback where it was: the tap that follows is
            // what says whether to play, and resuming here would turn it into a pause.
            if (scrubResumePlaying && phase == WaveformScrubView.SeekPhase.SETTLED) {
                scrubResumePlaying = false
                mediaPlayer?.takeIf { isPrepared }?.let {
                    runCatching { it.start() }
                    startTicking()
                }
            }
            val playing = mediaPlayer?.isPlayingSafe() == true
            waveformView.syncTo(positionMs, playing)
            // Reported straight from the scrub: the player is still on its way there, and asking
            // it would put the bar back where the drag started.
            lastReportedPositionMs = positionMs
            listener?.onVideoProgress(positionMs, durationMs(), playing)
        }

        private fun onDoubleTapSeek(xFraction: Float): Boolean {
            val forward = xFraction >= 2f / 3
            if (!forward && xFraction >= 1f / 3) return false
            val player = mediaPlayer?.takeIf { isPrepared } ?: return false
            return runCatching {
                val duration = player.duration
                val position = player.currentPosition
                // Only when there is somewhere to seek to.
                if (duration <= 0) return@runCatching false
                if (forward && duration - position <= 1_000) return@runCatching false
                if (!forward && position <= 1_000) return@runCatching false
                player.seekEndAware((position + if (forward) 10_000 else -10_000).coerceIn(0, duration))
                seekRippleDrawable.contentRect = videoView.fittedContentRect()
                seekRippleDrawable.startAnimation(leftSide = !forward)
                seekRippleDrawable.addTime(10_000)
                reportProgress()
                true
            }.getOrDefault(false)
        }

        /** The controls live in the fragment, below the send options, and drive this holder. */
        fun setPlaybackListener(listener: VideoPlaybackListener?) {
            this.listener = listener
            if (listener != null) reportProgress()
        }

        fun releasePlaybackControls(owner: VideoPlaybackListener?) {
            if (listener != null) owner?.onVideoControlsReleased(this)
            listener = null
        }

        override fun seekTo(positionMs: Int) {
            val player = mediaPlayer?.takeIf { isPrepared }
            // Nothing prepared yet, so remember it as the point playback will pick up from.
            player?.seekEndAware(positionMs) ?: run {
                resumePositionMs = positionMs
                lastReportedPositionMs = positionMs
            }
            reportProgress()
        }

        /**
         * The duration usually sits past the last frame, so a precise seek to it finds nothing
         * to render and the picture hangs. Aim at the final frame's own probed timestamp
         * instead, paused — a paused frame-accurate seek always displays its target.
         */
        private fun MediaPlayer.seekEndAware(positionMs: Int) {
            var target = positionMs
            val durationMs = runCatching { duration }.getOrDefault(0)
            if (durationMs > 0 && positionMs > durationMs - END_SEEK_WINDOW_MS) {
                target = endFrameMs.takeIf { it in 1..durationMs } ?: (durationMs - END_SEEK_WINDOW_MS).coerceAtLeast(0)
                if (!looping) runCatching { if (isPlayingSafe()) pause() }
            }
            lastReportedPositionMs = target
            seekToPrecise(target)
        }

        private fun durationMs() = mediaPlayer?.takeIf { isPrepared }?.let {
            runCatching { it.duration }.getOrDefault(0)
        }?.takeIf { it > 0 } ?: declaredDurationMs

        private fun onTick() {
            reportProgress()
            if (mediaPlayer?.isPlayingSafe() == true) videoView.postDelayed(ticker, VIDEO_PROGRESS_INTERVAL_MS.toLong())
        }

        private fun reportProgress() {
            val startedAt = if (DebugLog.enabled) SystemClock.uptimeMillis() else 0L
            val raw = mediaPlayer?.takeIf { isPrepared }?.let { runCatching { it.currentPosition }.getOrDefault(0) }
                    ?: resumePositionMs
            val playing = mediaPlayer?.isPlayingSafe() == true
            val duration = durationMs()
            val position = PlaybackPosition.smooth(raw, lastReportedPositionMs, duration, playing)
            lastReportedPositionMs = position
            if (audioUri == null) {
                playPauseButton.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
            } else {
                waveformView.durationMs = duration
                waveformView.setPosition(position, playing)
            }
            listener?.onVideoProgress(position, duration, playing)
            if (DebugLog.enabled) {
                val elapsed = SystemClock.uptimeMillis() - startedAt
                if (elapsed >= 100) DebugLog.w { "UPLOADPREVIEW video progress slow elapsedMs=$elapsed" }
            }
        }

        override fun togglePlayback() {
            val player = mediaPlayer
            if (player != null) {
                // Still preparing — the prepared listener will start it.
                if (!isPrepared) return
                if (player.isPlayingSafe()) {
                    player.pause()
                } else {
                    // Play from the end means play again: without the rewind it runs for a
                    // frame, completes and rewinds paused.
                    val durationMs = runCatching { player.duration }.getOrDefault(0)
                    val positionMs = runCatching { player.currentPosition }.getOrDefault(0)
                    if (durationMs > 0 && positionMs >= durationMs - END_SEEK_WINDOW_MS) {
                        player.seekToPrecise(0)
                        lastReportedPositionMs = 0
                    }
                    // Whatever left the poster over a live player, the next frame takes it down.
                    if (videoUri != null && bigImageView.isVisible) {
                        waitingForFirstFrame = true
                        videoView.isVisible = true
                    }
                    player.start()
                    startTicking()
                }
                return
            }
            wantsPlayback = true
            if (audioUri != null) {
                startPlayer()
                return
            }
            waitingForFirstFrame = true
            // A gone TextureView never gets a SurfaceTexture, so reveal it (still transparent)
            // before waiting for the surface.
            videoView.alpha = 0f
            videoView.isVisible = true
            if (surface != null) {
                startPlayer()
            }
        }

        /** Done with this attachment altogether: drop the player and go back to the poster. */
        fun release() {
            releasePlayer()
            resetToThumbnail()
        }

        /** Backgrounded: drop the player but keep the place — [release] would revert to the poster. */
        fun setInlineArtAllowed(allowed: Boolean) {
            inlineArtAllowed = allowed
            audioArtView.isVisible = audioArtView.drawable != null && allowed
        }

        fun setWaveformHeight(heightPx: Int) {
            if (waveformView.layoutParams.height == heightPx) return
            waveformView.updateLayoutParams { height = heightPx }
        }

        override fun suspendPlayback() {
            mediaPlayer?.let {
                resumePositionMs = runCatching { it.currentPosition }.getOrDefault(0)
                resumeWasPlaying = it.isPlayingSafe()
                capturePosterFromVideo()
            }
            releasePlayer()
        }

        /** Makes the on-screen frame the poster, so teardown gaps show the paused video, not black. */
        private fun capturePosterFromVideo() {
            val uri = videoUri ?: return
            if (!videoView.isAvailable || videoView.alpha != 1f) return
            if (videoWidth <= 0 || videoHeight <= 0) return
            // The no-arg getBitmap() stretches the buffer to the view's bounds, ignoring aspect.
            val size = videoView.contentSizeOverride ?: (videoWidth to videoHeight)
            val scale = minOf(1f, videoView.width.toFloat() / size.first, videoView.height.toFloat() / size.second)
            val width = (size.first * scale).toInt().coerceAtLeast(1)
            val height = (size.second * scale).toInt().coerceAtLeast(1)
            val frame = tracePlayback("capture-poster") {
                runCatching { videoView.getBitmap(width, height) }.getOrNull()
            } ?: return
            ownedVideoPoster = frame
            bigImageView.setImageBitmap(frame)
            bigImageView.tag = uri
        }

        fun resumePlaybackIfNeeded() {
            if (mediaPlayer != null || !wantsPlayback) return
            if (audioUri != null || surface != null) startPlayer()
        }

        private fun attachSurfaceListener() {
            if (listenerAttached) return
            listenerAttached = true
            videoView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    videoRenderer = VideoPreviewRenderer(
                            texture, width, height, videoView.contentSizeOverride, bigImageView.frameRate,
                            onReady = { input ->
                                if (videoView.surfaceTexture === texture) attachPlayerSurface(input)
                            },
                            onFailure = { failure ->
                                Timber.w(failure, "Video resolution preview failed; using direct playback")
                                if (videoView.surfaceTexture === texture) {
                                    // A GL driver failure must still leave the original playable.
                                    val direct = Surface(texture).also { fallbackSurface = it }
                                    attachPlayerSurface(direct)
                                }
                            },
                    )
                    videoView.setVideoSize(videoWidth, videoHeight)
                }

                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                    videoRenderer?.resize(width, height)
                    videoView.setVideoSize(videoWidth, videoHeight)
                }

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    // Remembered before the player goes, or coming back would start the clip again.
                    mediaPlayer?.let {
                        resumePositionMs = runCatching { it.currentPosition }.getOrDefault(0)
                        resumeWasPlaying = it.isPlayingSafe()
                    }
                    capturePosterFromVideo()
                    releasePlayer()
                    fallbackSurface?.release()
                    fallbackSurface = null
                    surface = null
                    videoRenderer?.release()
                    videoRenderer = null
                    // A dead surface renders black, so the poster covers the gap until the rebuilt
                    // player paints its first frame.
                    if (videoView.isVisible) {
                        waitingForFirstFrame = true
                        videoView.alpha = 0f
                        bigImageView.isVisible = true
                    }
                    return false
                }

                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                    if (waitingForFirstFrame) {
                        waitingForFirstFrame = false
                        videoView.alpha = 1f
                        bigImageView.isVisible = false
                    }
                }
            }
        }

        private fun attachPlayerSurface(input: Surface) {
            surface = input
            mediaPlayer?.setSurface(input)
            if (wantsPlayback && mediaPlayer == null) startPlayer()
        }

        private fun startPlayer() {
            val uri = videoUri ?: audioUri ?: return
            val activeSurface = surface
            if (videoUri != null && activeSurface == null) return
            if (videoUri != null) AttachmentViewerActivity.dismissPictureInPicture()
            releasePlayer()
            // Only surface-destroyed re-arms the reveal, and a quick trip through another activity can
            // keep the surface alive, so a poster that is up is armed here.
            if (videoUri != null && bigImageView.isVisible) waitingForFirstFrame = true
            try {
                mediaPlayer = MediaPlayer().apply {
                    activeSurface?.let { setSurface(it) }
                    setDataSource(view.context, uri)
                    isLooping = looping
                    setOnVideoSizeChangedListener { _, width, height ->
                        this@Holder.videoWidth = width
                        this@Holder.videoHeight = height
                        videoView.setVideoSize(width, height)
                    }
                    setOnPreparedListener {
                        isPrepared = true
                        if (endFrameMs < 0) {
                            Thread({
                                val probedMs = VideoLastFrame.probeMs(view.context, uri.toString())
                                // The holder may have moved on to another clip, whose end this is not.
                                view.post { if ((videoUri ?: audioUri) == uri) endFrameMs = probedMs }
                            }, "video-end-probe").start()
                        }
                        videoView.setVideoSize(this@Holder.videoWidth, this@Holder.videoHeight)
                        val resuming = resumePositionMs > 0
                        // Seeking a prepared player paints the frame, so a video left paused comes
                        // back showing where it was rather than black.
                        if (resuming) it.seekToPrecise(resumePositionMs)
                        if (wantsPlayback && (!resuming || resumeWasPlaying)) {
                            it.start()
                            startTicking()
                        }
                        reportProgress()
                    }
                    setOnCompletionListener {
                        wantsPlayback = false
                        resumePositionMs = 0
                        resumeWasPlaying = false
                        it.seekTo(0)
                        reportProgress()
                    }
                    setOnErrorListener { _, what, extra ->
                        // Reverting to the thumbnail silently leaves no trace of why playback died.
                        Timber.w("Attachment preview video error what=$what extra=$extra")
                        this@Holder.release()
                        true
                    }
                    prepareAsync()
                }
            } catch (failure: Throwable) {
                Timber.w(failure, "Failed to play attachment preview video")
                release()
            }
        }

        private fun startTicking() {
            videoView.removeCallbacks(ticker)
            videoView.post(ticker)
        }

        private fun releasePlayer() {
            videoView.removeCallbacks(ticker)
            isPrepared = false
            mediaPlayer?.let { player -> tracePlayback("release-player") { player.release() } }
            mediaPlayer = null
        }

        private inline fun <T> tracePlayback(operation: String, block: () -> T): T {
            if (!DebugLog.enabled) return block()
            val startedAt = SystemClock.uptimeMillis()
            DebugLog.i { "UPLOADPREVIEW video $operation begin" }
            return try {
                block()
            } finally {
                DebugLog.i { "UPLOADPREVIEW video $operation end elapsedMs=${SystemClock.uptimeMillis() - startedAt}" }
            }
        }

        private fun resetToThumbnail() {
            wantsPlayback = false
            waitingForFirstFrame = false
            resumePositionMs = 0
            resumeWasPlaying = false
            lastReportedPositionMs = 0
            videoWidth = 0
            videoHeight = 0
            // The view keeps its own aspect matrix, which would squeeze the next clip into the
            // shape of the one this holder was showing before.
            videoView.setVideoSize(0, 0)
            videoView.resetZoom()
            videoView.isVisible = false
            videoView.alpha = 0f
            bigImageView.isVisible = audioUri == null
            reportProgress()
        }

        /**
         * Plain seekTo lands on the previous sync frame, which on a typical clip is seconds
         * earlier — coming back from the background would jump to whatever keyframe preceded where
         * you actually were. Frame-accurate seeking only exists from API 26; below it the platform
         * offers nothing better.
         */
        private fun MediaPlayer.seekToPrecise(positionMs: Int) {
            videoRenderer?.resetFrameTiming()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                seekTo(positionMs.toLong(), MediaPlayer.SEEK_CLOSEST)
            } else {
                seekTo(positionMs)
                waveformView.syncTo(positionMs, mediaPlayer?.isPlayingSafe() == true)
            }
        }

        private fun MediaPlayer.isPlayingSafe() = try {
            isPlaying
        } catch (_: IllegalStateException) {
            false
        }

        companion object {
            private const val END_SEEK_WINDOW_MS = 250
        }
    }
}

/**
 * One attachment at a time is read, rather than a thread each when a pager flings — and tags and
 * artwork on their own queue, since reading a whole file for its peaks takes seconds and the cover
 * is a moment's work that should not wait behind it.
 */
internal val detailsLoader = Executors.newSingleThreadExecutor()
private val waveformLoader = Executors.newSingleThreadExecutor()

/** What the fragment's playback controls can ask of whichever attachment is on show. */
interface VideoPlaybackControls {
    fun togglePlayback()
    fun seekTo(positionMs: Int)

    /** Drops the decoder but keeps the position, for handing the clip to another screen. */
    fun suspendPlayback()

    /**
     * A touch the screen had no other use for, in raw screen coordinates. Audio pages spend it on
     * the waveform, so tapping or scrubbing works anywhere on the screen, not just over the page.
     */
    fun forwardScreenTouch(event: MotionEvent): Boolean = false
}

interface VideoPlaybackListener {
    /** Null when the attachment on show is not a video, and the controls should go away. */
    fun onVideoControlsAvailable(controls: VideoPlaybackControls?)

    /**
     * A holder is letting go of the controls. Identity matters: a recycled holder is unbound *after*
     * the incoming one has bound and claimed them, so an unconditional release would hide controls
     * that the page now on screen is driving.
     */
    fun onVideoControlsReleased(controls: VideoPlaybackControls)

    fun onVideoProgress(positionMs: Int, durationMs: Int, isPlaying: Boolean)
}
