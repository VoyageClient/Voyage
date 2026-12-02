/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.preview

import android.content.Context
import android.os.Parcelable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import im.vector.app.core.ui.views.ChoiceButtonStyle
import im.vector.app.databinding.BottomSheetAttachmentCompressionBinding
import im.vector.lib.strings.CommonPlurals
import im.vector.lib.strings.CommonStrings
import kotlinx.parcelize.Parcelize
import org.matrix.android.sdk.api.session.content.VideoUploadBitrate
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Parcelize
data class CompressionSettings(
        val quality: Int? = null,
        val width: Int? = null,
        val height: Int? = null,
        val linked: Boolean = true,
        val bitrate: Int? = null,
        val shortSide: Int? = null,
        val frameRate: Int? = null,
) : Parcelable {

    val isDefault: Boolean get() = frameRate == null && quality == null && width == null && height == null && bitrate == null && shortSide == null

    /** @param aspect source width over height, used to move the dimension the user did not type. */
    fun withWidth(value: Int, aspect: Float) =
            copy(width = value, height = if (linked) (value / aspect).roundToInt().coerceAtLeast(1) else height)

    fun withHeight(value: Int, aspect: Float) =
            copy(height = value, width = if (linked) (value * aspect).roundToInt().coerceAtLeast(1) else width)

    companion object {
        /** An SVG with no intrinsic size falls back to 300x150, as browsers size one. */
        fun recommendedRasterization(width: Int?, height: Int?): CompressionSettings {
            val w = width?.takeIf { it > 0 } ?: 300
            val h = height?.takeIf { it > 0 } ?: 150
            val scale = minOf(1f, 800f / minOf(w, h), 2048f / maxOf(w, h))
            return CompressionSettings(width = (w * scale).roundToInt().coerceAtLeast(1), height = (h * scale).roundToInt().coerceAtLeast(1))
        }

        const val STANDARD_QUALITY = 80
    }
}

enum class CompressionMedia(val title: Int, val defaultShortSide: Int) {
    PHOTO(CommonStrings.compression_photos, 800),
    ANIMATION(CommonStrings.compression_animations, 800),
    VIDEO(CommonStrings.compression_videos, 720),
}

data class CompressionProfile(val enabled: Boolean, val settings: CompressionSettings)

enum class CompressionPreset(val label: Int) {
    HIGH(CommonStrings.compression_preset_high),
    BALANCED(CommonStrings.compression_preset_balanced),
    SMALL(CommonStrings.compression_preset_small);

    /** With a [source], fitted to it: never above its bitrate or frame rate, and Small stays below the source. */
    fun settings(media: CompressionMedia, source: CompressionSource? = null): CompressionSettings {
        val base = when (this) {
            BALANCED -> CompressionSettings()
            HIGH -> when (media) {
                CompressionMedia.PHOTO -> CompressionSettings(shortSide = 1600, quality = 90)
                CompressionMedia.ANIMATION -> CompressionSettings(shortSide = 1080, quality = 90)
                CompressionMedia.VIDEO -> CompressionSettings(shortSide = 1080, bitrate = 5_000_000)
            }
            SMALL -> when (media) {
                CompressionMedia.PHOTO -> CompressionSettings(shortSide = 480, quality = 60)
                CompressionMedia.ANIMATION -> CompressionSettings(shortSide = 480, quality = 60, frameRate = 15)
                CompressionMedia.VIDEO -> CompressionSettings(shortSide = 480, frameRate = 30, bitrate = 800_000)
            }
        }
        val sourceRate = source?.bitrate
        val fitted = if (this == SMALL && media == CompressionMedia.VIDEO && sourceRate != null) {
            base.copy(bitrate = minOf(base.bitrate ?: sourceRate, sourceRate / 2).coerceAtLeast(1))
        } else {
            base
        }
        return fitted.fittedTo(source)
    }

    companion object {
        fun matching(media: CompressionMedia, settings: CompressionSettings, source: CompressionSource? = null): CompressionPreset? {
            val fitted = settings.fittedTo(source).copy(linked = true)
            return values().firstOrNull { fitted == it.settings(media, source) }
        }
    }
}

/** Drops a frame-rate cap at or above the source's and caps the bitrate at the source's. */
fun CompressionSettings.fittedTo(source: CompressionSource?): CompressionSettings {
    if (source == null) return this
    val sourceFps = source.fps
    val sourceRate = source.bitrate
    return copy(
            frameRate = frameRate?.takeIf { sourceFps == null || it < sourceFps },
            bitrate = if (sourceRate != null) bitrate?.coerceAtMost(sourceRate) else bitrate,
    )
}

/** What is known about the file being compressed; absent on the settings screen, which has none. */
data class CompressionSource(
        val width: Int,
        val height: Int,
        val fps: Float? = null,
        val bitrate: Int? = null,
        val durationUs: Long = 0,
        val audioBitrate: Int = 0,
)

private enum class BitrateUnit(val label: Int) {
    KBPS(CommonStrings.compression_unit_kbps),
    MBPS(CommonStrings.compression_unit_mbps),
    FILE_SIZE(CommonStrings.compression_unit_megabytes),
}

// Labeled MB, but binary like the app's other file sizes.
private const val BYTES_PER_MEGABYTE = 1024.0 * 1024.0

/**
 * The presets, quality slider, frame-rate buttons and bitrate controls of the compression sheet,
 * shared by the attachment preview and the per-media defaults in settings. Resolution stays with
 * the callers, which edit it differently; it lives in the details block that only Custom shows.
 */
class CompressionSheetControls(
        private val binding: BottomSheetAttachmentCompressionBinding,
        private val media: CompressionMedia,
        private val source: CompressionSource?,
        qualityLabel: Int = CommonStrings.attachment_compression_quality,
        showPresets: Boolean = true,
        allowOriginal: Boolean = true,
        private val onChange: (fromPreset: Boolean) -> Unit,
) {
    private val context: Context = binding.root.context
    var settings = CompressionSettings()
        private set
    var original = false
        private set

    // Stays on once picked, even if later edits happen to land on a preset's values.
    private var custom = false
    private val presetsShown = showPresets
    private val style = ChoiceButtonStyle(context)
    private val presetButtons = mutableMapOf<CompressionPreset, TextView>()
    private var originalButton: TextView? = null
    private var customButton: TextView? = null

    private val maxBitrate = source?.bitrate?.takeIf { it > 0 } ?: MAX_BITRATE
    private val minBitrate = minOf(if (media == CompressionMedia.VIDEO) 100_000 else 10_000, maxBitrate / 10).coerceAtLeast(1)
    private var unit = if (media == CompressionMedia.VIDEO) BitrateUnit.MBPS else BitrateUnit.KBPS
    private var writingBitrate = false
    private var qualityAvailable = media != CompressionMedia.VIDEO

    init {
        binding.compressionQualityLabel.setText(qualityLabel)
        binding.compressionQualitySeekBar.contentDescription = context.getString(qualityLabel)
        if (showPresets) buildPresets(allowOriginal)
        buildFrameRates()
        setupQuality()
        setupBitrate()
    }

    fun bind(settings: CompressionSettings, original: Boolean) {
        this.settings = settings.fittedTo(source)
        this.original = original
        custom = !original && CompressionPreset.matching(media, this.settings, source) == null
        render()
    }

    /** Takes edits made outside these controls, e.g. to the resolution, without re-rendering them. */
    fun update(settings: CompressionSettings) {
        this.settings = settings
        renderPresets()
    }

    fun showQuality(visible: Boolean) {
        qualityAvailable = visible && media != CompressionMedia.VIDEO
        binding.compressionQualityHeading.isVisible = qualityAvailable
        binding.compressionQualitySeekBar.isVisible = qualityAvailable
    }

    /** The frame rate the upload will run at, or null when it can't be told. */
    fun effectiveFrameRate(): Float? {
        val cap = settings.frameRate?.toFloat()
        val sourceFps = source?.fps
        return when {
            cap == null -> sourceFps
            sourceFps == null -> cap
            else -> minOf(cap, sourceFps)
        }
    }

    /** The bitrate the upload will target, or null when the encoder picks it from quality instead. */
    fun effectiveBitrate(): Int? {
        val sourceRate = source?.bitrate?.takeIf { it > 0 }
        return when {
            media == CompressionMedia.PHOTO -> null
            media == CompressionMedia.VIDEO && sourceRate != null ->
                VideoUploadBitrate.forUpload(sourceRate, source?.fps ?: 0f, settings.bitrate, settings.frameRate)
            sourceRate != null -> settings.bitrate?.coerceAtMost(sourceRate)
            else -> settings.bitrate
        }
    }

    /** Bitrate times duration, for media whose size follows from its bitrate; null otherwise. */
    fun estimatedBytes(): Long? {
        val durationUs = source?.durationUs?.takeIf { it > 0 } ?: return null
        val rate = effectiveBitrate() ?: return null
        return VideoUploadBitrate.estimatedBytes(rate, audioBitrate(), durationUs)
    }

    private fun render() {
        renderPresets()
        binding.compressionQualitySeekBar.progress = settings.quality ?: CompressionSettings.STANDARD_QUALITY
        binding.compressionQualityValue.text = context.getString(CommonStrings.attachment_compression_percent, binding.compressionQualitySeekBar.progress)
        renderFrameRates()
        renderBitrate(updateField = true)
    }

    private fun renderPresets() {
        if (!presetsShown) return
        val matched = CompressionPreset.matching(media, settings, source)
        if (!original && matched == null) custom = true
        originalButton?.let { style.apply(it, original) }
        presetButtons.forEach { (preset, button) -> style.apply(button, !original && !custom && preset == matched) }
        customButton?.let { style.apply(it, !original && custom) }
        binding.compressionDetails.isVisible = !original && custom
    }

    private fun addChoice(row: LinearLayout, text: CharSequence, onClick: () -> Unit): TextView = TextView(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        gravity = Gravity.CENTER
        textSize = CHOICE_TEXT_SP
        maxLines = 2
        this.text = text
        setOnClickListener { onClick() }
        row.addView(this)
    }

    private fun buildPresets(allowOriginal: Boolean) {
        val row = binding.compressionPresets
        row.isVisible = true
        if (allowOriginal) {
            originalButton = addChoice(row, context.getString(CommonStrings.compression_preset_original)) {
                original = true
                custom = false
                render()
                onChange(true)
            }
        }
        CompressionPreset.values().forEach { preset ->
            presetButtons[preset] = addChoice(row, context.getString(preset.label)) {
                original = false
                custom = false
                settings = preset.settings(media, source).copy(linked = settings.linked)
                render()
                onChange(true)
            }
        }
        customButton = addChoice(row, context.getString(CommonStrings.compression_preset_custom)) {
            original = false
            custom = true
            render()
            onChange(true)
        }
    }

    private fun setupQuality() {
        showQuality(true)
        binding.compressionQualitySeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                binding.compressionQualityValue.text = context.getString(CommonStrings.attachment_compression_percent, progress)
                if (!fromUser) return
                settings = settings.copy(quality = progress)
                renderPresets()
                onChange(false)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
    }

    private fun buildFrameRates() {
        val motion = media != CompressionMedia.PHOTO
        binding.compressionFrameRateHeading.isVisible = motion
        binding.compressionFrameRateRow.isVisible = motion
        binding.compressionFrameRateSeekBar.isVisible = motion
        if (!motion) return
        binding.compressionFrameRateDown.text = context.getString(CommonStrings.media_info_frame_rate_value, "−$FRAME_RATE_STEP")
        binding.compressionFrameRateUp.text = context.getString(CommonStrings.media_info_frame_rate_value, "+$FRAME_RATE_STEP")
        binding.compressionFrameRateDown.setOnClickListener { stepFrameRate(-FRAME_RATE_STEP) }
        binding.compressionFrameRateUp.setOnClickListener { stepFrameRate(FRAME_RATE_STEP) }
        // One FPS per position, from 1 up to the source's own rate at the far end.
        binding.compressionFrameRateSeekBar.max = (frameRateCeiling(source?.fps) - 1).coerceAtLeast(0)
        binding.compressionFrameRateSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) selectFrameRate((progress + 1).takeIf { progress < seekBar.max })
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
    }

    private fun stepFrameRate(delta: Int) {
        val ceiling = frameRateCeiling(source?.fps)
        val next = ((settings.frameRate ?: ceiling) + delta).coerceAtLeast(1)
        selectFrameRate(next.takeIf { it < ceiling })
    }

    private fun selectFrameRate(value: Int?) {
        if (value == settings.frameRate) return
        settings = settings.copy(frameRate = value)
        renderFrameRates()
        renderPresets()
        onChange(false)
    }

    private fun renderFrameRates() {
        if (media == CompressionMedia.PHOTO) return
        val sourceFps = source?.fps?.takeIf { it.isFinite() && it > 0 }
        val value = settings.frameRate?.takeIf { cap -> sourceFps == null || cap < sourceFps }
        val slider = binding.compressionFrameRateSeekBar
        slider.isEnabled = slider.max > 0
        slider.progress = value?.minus(1)?.coerceAtMost(slider.max) ?: slider.max
        binding.compressionFrameRateDown.isEnabled = value != 1
        binding.compressionFrameRateUp.isEnabled = value != null
        binding.compressionFrameRateDown.alpha = if (value != 1) 1f else DISABLED_ALPHA
        binding.compressionFrameRateUp.alpha = if (value != null) 1f else DISABLED_ALPHA
        binding.compressionFrameRateValue.text = when {
            value == null -> sourceFps?.let { context.getString(CommonStrings.compression_frame_rate_original, formatFrameRate(context, it)) }
                    ?: context.getString(CommonStrings.compression_preset_original)
            else -> sourceFps?.let { frameRateDivisor(it, value) }
                    ?.let {
                        context.resources.getQuantityString(CommonPlurals.compression_frame_rate_fraction, it, formatFrameRate(context, value.toFloat()), it)
                    }
                    ?: formatFrameRate(context, value.toFloat())
        }
    }

    private fun setupBitrate() {
        val motion = media != CompressionMedia.PHOTO
        binding.compressionBitrateHeading.isVisible = motion
        binding.compressionBitrateSeekBar.isVisible = motion
        binding.compressionBitrateRow.isVisible = motion
        if (!motion) return
        binding.compressionBitrateSeekBar.max = SLIDER_STEPS
        binding.compressionBitrateSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                settings = settings.copy(bitrate = bitrateAt(progress))
                renderPresets()
                renderBitrate(updateField = true)
                onChange(false)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        binding.compressionBitrateField.doAfterTextChanged { text ->
            if (writingBitrate) return@doAfterTextChanged
            val typed = text?.toString()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 }
            settings = settings.copy(bitrate = typed?.let(::bitrateFromField))
            renderPresets()
            renderBitrate(updateField = false)
            onChange(false)
        }
        binding.compressionBitrateUnit.setOnClickListener { anchor ->
            val units = BitrateUnit.values().filter { it != BitrateUnit.FILE_SIZE || (source?.durationUs ?: 0) > 0 }
            PopupMenu(context, anchor, Gravity.NO_GRAVITY, 0, com.google.android.material.R.style.Widget_MaterialComponents_PopupMenu).apply {
                units.forEachIndexed { index, choice -> menu.add(0, index, index, choice.label) }
                setOnMenuItemClickListener { item ->
                    unit = units[item.itemId]
                    renderBitrate(updateField = true)
                    true
                }
            }.show()
        }
    }

    private fun renderBitrate(updateField: Boolean) {
        if (media == CompressionMedia.PHOTO) return
        val rate = settings.bitrate
        binding.compressionBitrateSeekBar.progress = positionOf(rate)
        binding.compressionBitrateUnit.setText(unit.label)
        if (updateField) {
            writingBitrate = true
            binding.compressionBitrateField.setText(rate?.let(::fieldValueOf).orEmpty())
            binding.compressionBitrateField.setSelection(binding.compressionBitrateField.length())
            writingBitrate = false
        }
        binding.compressionBitrateField.error = if (rate != null && source?.bitrate != null && rate > maxBitrate) {
            context.getString(CommonStrings.compression_bitrate_capped)
        } else {
            null
        }
    }

    private fun bitrateAt(position: Int): Int? {
        if (position <= 0) return null
        val fraction = (position - 1).toDouble() / (SLIDER_STEPS - 1)
        return exp(ln(minBitrate.toDouble()) + fraction * ln(maxBitrate.toDouble() / minBitrate)).roundToLong().toInt().coerceIn(1, maxBitrate)
    }

    private fun positionOf(rate: Int?): Int {
        if (rate == null) return 0
        if (maxBitrate <= minBitrate) return SLIDER_STEPS
        val fraction = ln(rate.coerceIn(minBitrate, maxBitrate).toDouble() / minBitrate) / ln(maxBitrate.toDouble() / minBitrate)
        return 1 + (fraction * (SLIDER_STEPS - 1)).roundToInt()
    }

    private fun fieldValueOf(rate: Int): String = when (unit) {
        BitrateUnit.KBPS -> (rate / 1000.0).roundToLong().toString()
        BitrateUnit.MBPS -> FIELD_FORMAT.format(rate / 1_000_000.0)
        BitrateUnit.FILE_SIZE -> {
            val bytes = VideoUploadBitrate.estimatedBytes(rate, audioBitrate(), source?.durationUs ?: 0)
            FIELD_FORMAT.format(bytes / BYTES_PER_MEGABYTE)
        }
    }

    private fun bitrateFromField(value: Double): Int {
        val rate = when (unit) {
            BitrateUnit.KBPS -> value * 1000
            BitrateUnit.MBPS -> value * 1_000_000
            BitrateUnit.FILE_SIZE -> {
                val durationUs = source?.durationUs?.takeIf { it > 0 } ?: return 1
                value * BYTES_PER_MEGABYTE * 8_000_000 / durationUs - audioBitrate()
            }
        }
        return rate.coerceIn(1.0, Int.MAX_VALUE.toDouble()).toInt()
    }

    private fun audioBitrate() = if (media == CompressionMedia.VIDEO) source?.audioBitrate ?: 0 else 0

    companion object {
        private const val SLIDER_STEPS = 1000
        private const val MAX_BITRATE = 20_000_000
        private const val FRAME_RATE_STEP = 5
        private const val CHOICE_TEXT_SP = 13f
        private const val DISABLED_ALPHA = 0.4f
        private val FIELD_FORMAT = DecimalFormat("0.##", DecimalFormatSymbols(Locale.ROOT))
    }
}

private const val MAX_FRAME_RATE = 240

/** The first whole rate that is no longer a cap: the source's, rounded up. */
internal fun frameRateCeiling(sourceFps: Float?): Int =
        sourceFps?.takeIf { it.isFinite() && it > 0 }?.let { ceil(it - 0.01f).toInt().coerceAtLeast(1) } ?: (MAX_FRAME_RATE + 1)

/** N when [rate] keeps every Nth frame of [sourceFps], which keeps motion even. */
internal fun frameRateDivisor(sourceFps: Float, rate: Int): Int? {
    if (rate < 1) return null
    val divisor = (sourceFps / rate).roundToInt()
    return divisor.takeIf { it in 2..4 && abs(sourceFps / it - rate) < 0.05f }
}

private fun formatNumber(value: Float): String = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(value.toDouble())

fun formatFrameRate(context: Context, fps: Float): String = context.getString(CommonStrings.media_info_frame_rate_value, formatNumber(fps))

fun formatBitrate(context: Context, rate: Int): String = if (rate < 1_000_000) {
    context.getString(CommonStrings.compression_kbps, (rate / 1000.0).roundToLong().coerceAtLeast(1).toString())
} else {
    context.getString(CommonStrings.compression_mbps, NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(rate / 1_000_000.0))
}

/** One line for the settings list, e.g. "Balanced · 720 px · original frame rate · automatic bitrate". */
fun CompressionProfile.summary(context: Context, media: CompressionMedia): String {
    if (!enabled) return context.getString(CommonStrings.compression_summary_disabled)
    val preset = CompressionPreset.matching(media, settings)
    val parts = mutableListOf(
            context.getString(preset?.label ?: CommonStrings.compression_preset_custom),
            context.getString(CommonStrings.compression_summary_short_side, settings.shortSide ?: media.defaultShortSide),
    )
    if (media != CompressionMedia.PHOTO) {
        parts += settings.frameRate?.let { formatFrameRate(context, it.toFloat()) }
                ?: context.getString(CommonStrings.compression_summary_original_fps)
    }
    if (media != CompressionMedia.VIDEO) {
        parts += context.getString(CommonStrings.compression_summary_quality, settings.quality ?: CompressionSettings.STANDARD_QUALITY)
    }
    if (media == CompressionMedia.VIDEO || settings.bitrate != null) {
        parts += settings.bitrate?.let { formatBitrate(context, it) } ?: context.getString(CommonStrings.compression_summary_auto_bitrate)
    }
    return parts.joinToString(" · ")
}
