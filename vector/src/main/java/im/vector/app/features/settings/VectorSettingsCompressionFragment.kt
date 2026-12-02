/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.settings

import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetDialog
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.R
import im.vector.app.core.extensions.setExpandedContentView
import im.vector.app.core.preference.VectorPreference
import im.vector.app.databinding.BottomSheetAttachmentCompressionBinding
import im.vector.app.features.attachments.preview.CompressionMedia
import im.vector.app.features.attachments.preview.CompressionProfile
import im.vector.app.features.attachments.preview.CompressionSettings
import im.vector.app.features.attachments.preview.CompressionSheetControls
import im.vector.app.features.attachments.preview.summary
import im.vector.lib.mediatranscode.VideoEditExporter
import im.vector.lib.strings.CommonStrings
import javax.inject.Inject

@AndroidEntryPoint
class VectorSettingsCompressionFragment : VectorSettingsBaseFragment() {

    @Inject lateinit var vectorPreferences: VectorPreferences

    override var titleRes = CommonStrings.attachment_compression_title
    override val preferenceXmlRes = R.xml.vector_settings_compression

    override fun bindPref() {
        CompressionMedia.values().forEach { media ->
            val preference = findPreference<VectorPreference>(media.preferenceKey) ?: return@forEach
            if (media == CompressionMedia.VIDEO && !VideoEditExporter.isSupported()) {
                preference.isEnabled = false
                preference.setSummary(CommonStrings.compression_video_unsupported)
                return@forEach
            }
            renderSummary(media)
            preference.setOnPreferenceClickListener {
                editCompressionProfile(media)
                true
            }
        }
    }

    private val CompressionMedia.preferenceKey get() = "compression_${name.lowercase()}"

    private fun renderSummary(media: CompressionMedia) {
        findPreference<VectorPreference>(media.preferenceKey)?.summary = vectorPreferences.compressionProfile(media).summary(requireContext(), media)
    }

    private fun editCompressionProfile(media: CompressionMedia) {
        val dialog = BottomSheetDialog(requireContext())
        val binding = BottomSheetAttachmentCompressionBinding.inflate(LayoutInflater.from(dialog.context))
        dialog.setExpandedContentView(binding.root)
        val profile = vectorPreferences.compressionProfile(media)
        binding.compressionTitle.setText(media.title)
        binding.compressionResolutionLabel.setText(CommonStrings.compression_short_side)
        binding.compressionWidth.hint = media.defaultShortSide.toString()
        binding.compressionHeight.isVisible = false
        binding.compressionSeparator.isVisible = false
        binding.compressionLinkToggle.isVisible = false
        binding.compressionSourceLabel.isVisible = false

        var writingField = false
        lateinit var controls: CompressionSheetControls
        fun renderShortSide() {
            writingField = true
            binding.compressionWidth.setText(controls.settings.shortSide?.toString().orEmpty())
            binding.compressionWidth.isEnabled = !controls.original
            writingField = false
        }
        controls = CompressionSheetControls(
                binding,
                media,
                source = null,
                qualityLabel = if (media == CompressionMedia.PHOTO) CommonStrings.compression_jpeg_quality else CommonStrings.attachment_compression_quality,
        ) { fromPreset -> if (fromPreset) renderShortSide() }
        controls.bind(profile.settings, original = !profile.enabled)
        renderShortSide()

        binding.compressionWidth.doAfterTextChanged {
            if (writingField) return@doAfterTextChanged
            val side = it?.toString()?.toIntOrNull()?.takeIf { value -> value > 0 }
            controls.update(controls.settings.copy(shortSide = side))
        }
        binding.compressionReset.setOnClickListener {
            controls.bind(CompressionSettings(), original = false)
            renderShortSide()
        }
        binding.compressionDone.setOnClickListener {
            val value = binding.compressionWidth.text.toString()
            val side = value.toIntOrNull()
            if (value.isNotEmpty() && (side == null || side <= 0)) {
                binding.compressionWidth.error = getString(CommonStrings.compression_positive_size)
                return@setOnClickListener
            }
            vectorPreferences.setCompressionProfile(media, CompressionProfile(!controls.original, controls.settings.copy(shortSide = side)))
            renderSummary(media)
            dialog.dismiss()
        }
        dialog.show()
    }
}
