/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.settings

import android.text.InputType
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.preference.VectorEditTextPreference
import im.vector.app.core.preference.VectorListPreference
import im.vector.app.core.preference.VectorPreferenceCategoryWithAction
import im.vector.app.core.preference.VectorSwitchPreference
import im.vector.app.core.utils.TextUtils
import im.vector.app.features.attachments.preview.CompressionMedia
import im.vector.app.features.attachments.preview.CompressionPreset
import im.vector.app.features.attachments.preview.CompressionProfile
import im.vector.app.features.attachments.preview.CompressionSettings
import im.vector.app.features.attachments.preview.formatBitrate
import im.vector.app.features.attachments.preview.formatFrameRate
import im.vector.lib.mediatranscode.VideoEditExporter
import im.vector.lib.strings.CommonStrings
import javax.inject.Inject

@AndroidEntryPoint
class VectorSettingsCompressionFragment : VectorSettingsBaseFragment() {

    @Inject lateinit var vectorPreferences: VectorPreferences

    override var titleRes = CommonStrings.attachment_compression_title
    override val preferenceXmlRes = R.xml.vector_settings_compression

    override fun bindPref() {
        CompressionMedia.values().forEach(::bindSection)
    }

    private fun key(media: CompressionMedia, field: String) = "compression_${media.name.lowercase()}_$field"

    private inline fun <reified T : Preference> CompressionMedia.pref(field: String): T? = findPreference(key(this, field))

    private fun bindSection(media: CompressionMedia) {
        val category = media.pref<VectorPreferenceCategoryWithAction>("category") ?: return
        val enabled = media.pref<VectorSwitchPreference>("enabled")
        if (media == CompressionMedia.VIDEO && !VideoEditExporter.isSupported()) {
            category.isActionVisible = false
            for (index in 0 until category.preferenceCount) category.getPreference(index).isEnabled = false
            enabled?.isChecked = false
            enabled?.setSummary(CommonStrings.compression_video_unsupported)
            return
        }
        category.actionClickListener = {
            AlertDialog.Builder(requireContext())
                    .setTitle(CommonStrings.action_reset)
                    .setMessage(CommonStrings.compression_reset_confirmation)
                    .setPositiveButton(CommonStrings.action_reset) { _, _ ->
                        vectorPreferences.resetCompression(media)
                        render(media)
                    }
                    .setNegativeButton(CommonStrings.action_cancel, null)
                    .show()
        }
        enabled?.setOnPreferenceChangeListener { _, value ->
            updateProfile(media) { it.copy(enabled = value as Boolean) }
            true
        }
        media.pref<VectorListPreference>("preset")?.setOnPreferenceChangeListener { _, value ->
            val preset = CompressionPreset.values().firstOrNull { it.name == value } ?: return@setOnPreferenceChangeListener false
            updateProfile(media) { it.copy(settings = preset.settings(media)) }
            false
        }
        media.pref<VectorEditTextPreference>("short_side")?.bindNumber { side ->
            updateProfile(media) { it.copy(settings = it.settings.copy(shortSide = side)) }
        }
        media.pref<SeekBarPreference>("quality")?.setOnPreferenceChangeListener { _, value ->
            val quality = (value as Int).takeIf { it != CompressionSettings.STANDARD_QUALITY }
            updateProfile(media) { it.copy(settings = it.settings.copy(quality = quality)) }
            true
        }
        media.pref<VectorListPreference>("frame_rate")?.apply {
            setOnPreferenceChangeListener { _, value ->
                val fps = value.toString().toIntOrNull()?.takeIf { it > 0 }
                updateProfile(media) { it.copy(settings = it.settings.copy(frameRate = fps)) }
                false
            }
        }
        media.pref<VectorEditTextPreference>("bitrate")?.bindNumber { kbps ->
            updateProfile(media) { it.copy(settings = it.settings.copy(bitrate = kbps?.times(1000))) }
        }
        media.pref<VectorListPreference>("min_size")?.apply {
            entries = MINIMUM_SIZES.map { if (it == 0L) getString(CommonStrings.compression_any_size) else TextUtils.formatFileSize(requireContext(), it, true) }
                    .toTypedArray()
            entryValues = MINIMUM_SIZES.map { it.toString() }.toTypedArray()
            setOnPreferenceChangeListener { _, value ->
                vectorPreferences.setCompressionMinimumBytes(media, value.toString().toLong())
                render(media)
                true
            }
        }
        render(media)
    }

    /** Empty means the default; anything else must be a positive whole number. */
    private fun VectorEditTextPreference.bindNumber(onChange: (Int?) -> Unit) {
        setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_NUMBER }
        setOnPreferenceChangeListener { _, value ->
            val text = value.toString().trim()
            val number = text.toIntOrNull()
            if (text.isNotEmpty() && (number == null || number <= 0)) {
                Toast.makeText(requireContext(), CommonStrings.compression_positive_number, Toast.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            onChange(number)
            false
        }
    }

    private fun updateProfile(media: CompressionMedia, change: (CompressionProfile) -> CompressionProfile) {
        vectorPreferences.setCompressionProfile(media, change(vectorPreferences.compressionProfile(media)))
        render(media)
    }

    private fun render(media: CompressionMedia) {
        val profile = vectorPreferences.compressionProfile(media)
        val settings = profile.settings
        media.pref<VectorPreferenceCategoryWithAction>("category")?.isActionEnabled = !vectorPreferences.isCompressionDefault(media)
        media.pref<VectorSwitchPreference>("enabled")?.isChecked = profile.enabled
        media.pref<VectorListPreference>("preset")?.apply {
            val preset = CompressionPreset.matching(media, settings)
            value = preset?.name ?: CUSTOM
            summary = getString(preset?.label ?: CommonStrings.compression_preset_custom)
        }
        media.pref<VectorEditTextPreference>("short_side")?.apply {
            text = settings.shortSide?.toString().orEmpty()
            summary = settings.shortSide?.let { getString(CommonStrings.compression_resolution_value, it) }
                    ?: getString(CommonStrings.compression_resolution_default, media.defaultShortSide)
        }
        media.pref<SeekBarPreference>("quality")?.value = settings.quality ?: CompressionSettings.STANDARD_QUALITY
        media.pref<VectorListPreference>("frame_rate")?.apply {
            // A rate saved before this list existed stays selectable.
            val rates = (FRAME_RATES + listOfNotNull(settings.frameRate)).distinct().sortedByDescending { if (it == 0) Int.MAX_VALUE else it }
            entries = rates.map { if (it == 0) getString(CommonStrings.compression_preset_original) else formatFrameRate(requireContext(), it.toFloat()) }
                    .toTypedArray()
            entryValues = rates.map { it.toString() }.toTypedArray()
            value = (settings.frameRate ?: 0).toString()
        }
        media.pref<VectorEditTextPreference>("bitrate")?.apply {
            text = settings.bitrate?.div(1000)?.toString().orEmpty()
            summary = settings.bitrate?.let { formatBitrate(requireContext(), it) } ?: getString(CommonStrings.compression_auto_bitrate)
        }
        media.pref<VectorListPreference>("min_size")?.value = vectorPreferences.compressionMinimumBytes(media).toString()
        listOf("preset", "short_side", "quality", "frame_rate", "bitrate", "min_size").forEach { field ->
            media.pref<Preference>(field)?.isEnabled = profile.enabled
        }
    }

    companion object {
        private const val CUSTOM = "CUSTOM"
        private val FRAME_RATES = listOf(0, 60, 30, 25, 24, 20, 15, 12, 10, 5)
        private val MINIMUM_SIZES = listOf(0L, 64L, 128L, 256L, 512L, 1024L, 2048L, 5120L, 10240L, 25600L, 51200L).map { it * 1024 }
    }
}
