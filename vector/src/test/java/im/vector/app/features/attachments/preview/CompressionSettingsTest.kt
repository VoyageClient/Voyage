/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.attachments.preview

import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test

/**
 * The resolution boxes have been the source of every compression bug so far: a size that was typed
 * but never sent, and a pair of boxes that only half filled in.
 */
class CompressionSettingsTest {

    private val widescreen = 1920f / 1080f

    @Test
    fun `an untouched setting asks for nothing`() {
        CompressionSettings().isDefault shouldBeEqualTo true
        CompressionSettings(quality = 50).isDefault shouldBeEqualTo false
        CompressionSettings(width = 640, height = 360).isDefault shouldBeEqualTo false
    }

    @Test
    fun `typing one dimension moves the other while the link holds`() {
        val typed = CompressionSettings().withWidth(960, widescreen)

        typed.width shouldBeEqualTo 960
        typed.height shouldBeEqualTo 540
    }

    @Test
    fun `typing a height moves the width the same way`() {
        val typed = CompressionSettings().withHeight(540, widescreen)

        typed.width shouldBeEqualTo 960
        typed.height shouldBeEqualTo 540
    }

    @Test
    fun `breaking the link leaves the other dimension alone`() {
        val unlinked = CompressionSettings(width = 1920, height = 1080, linked = false)

        unlinked.withWidth(960, widescreen).height shouldBeEqualTo 1080
        unlinked.withHeight(540, widescreen).width shouldBeEqualTo 1920
    }

    @Test
    fun `a dimension never rounds away to nothing`() {
        // A very wide source and a tiny width would otherwise ask for a zero-pixel height.
        val squashed = CompressionSettings().withWidth(1, aspect = 100f)

        squashed.height shouldBeEqualTo 1
    }

    @Test
    fun `a half-filled pair is still resolved to both sides`() {
        // The compressors need a complete pair; a width with a null height used to be dropped.
        val fromWidthAlone = CompressionSettings(width = null, height = null).withWidth(640, widescreen)

        (fromWidthAlone.width != null && fromWidthAlone.height != null) shouldBeEqualTo true
    }

    @Test
    fun `untouched settings read as the balanced preset`() {
        CompressionPreset.matching(CompressionMedia.VIDEO, CompressionSettings()) shouldBeEqualTo CompressionPreset.BALANCED
    }

    @Test
    fun `each preset recognizes its own settings, whatever the aspect lock`() {
        CompressionMedia.values().forEach { media ->
            CompressionPreset.values().forEach { preset ->
                CompressionPreset.matching(media, preset.settings(media).copy(linked = false)) shouldBeEqualTo preset
            }
        }
    }

    @Test
    fun `presets never ask for more than the source has`() {
        val source = CompressionSource(width = 1920, height = 1080, fps = 24f, bitrate = 3_000_000, durationUs = 10_000_000)
        CompressionPreset.HIGH.settings(CompressionMedia.VIDEO, source).bitrate shouldBeEqualTo 3_000_000
        val small = CompressionPreset.SMALL.settings(CompressionMedia.VIDEO, source)
        small.frameRate shouldBeEqualTo null
        small.bitrate shouldBeEqualTo 800_000
        CompressionPreset.SMALL.settings(CompressionMedia.VIDEO, source.copy(bitrate = 1_000_000)).bitrate shouldBeEqualTo 500_000
    }

    @Test
    fun `a saved default above the source still reads as its preset`() {
        val source = CompressionSource(width = 1920, height = 1080, fps = 30f, bitrate = 3_000_000)
        val saved = CompressionPreset.HIGH.settings(CompressionMedia.VIDEO)
        CompressionPreset.matching(CompressionMedia.VIDEO, saved, source) shouldBeEqualTo CompressionPreset.HIGH
    }

    @Test
    fun `the frame-rate slider ends at the source's rate, rounded up`() {
        frameRateCeiling(59.94f) shouldBeEqualTo 60
        frameRateCeiling(30f) shouldBeEqualTo 30
        frameRateCeiling(30.004f) shouldBeEqualTo 30
        frameRateCeiling(null) shouldBeEqualTo 241
    }

    @Test
    fun `only even divisions of the source read as keeping every nth frame`() {
        frameRateDivisor(60f, 30) shouldBeEqualTo 2
        frameRateDivisor(59.94f, 15) shouldBeEqualTo 4
        frameRateDivisor(60f, 24) shouldBeEqualTo null
        frameRateDivisor(30f, 25) shouldBeEqualTo null
    }

    @Test
    fun `an exact size or a tweak away from a preset is custom`() {
        val small = CompressionPreset.SMALL.settings(CompressionMedia.VIDEO)
        CompressionPreset.matching(CompressionMedia.VIDEO, small.copy(frameRate = 24)) shouldBeEqualTo null
        CompressionPreset.matching(CompressionMedia.PHOTO, CompressionSettings(width = 640, height = 480)) shouldBeEqualTo null
    }
}
