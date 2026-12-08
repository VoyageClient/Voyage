/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.profile

import io.mockk.mockk
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.android.sdk.api.session.profile.ColorPreference
import org.matrix.android.sdk.api.session.profile.Pronoun
import org.matrix.android.sdk.internal.di.MoshiProvider

class SharedProfileStoresTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val alice = "@alice:example.org"
    private val color = ColorPreference.fromHex("#336699")
    private val pronouns = listOf(Pronoun("she/her", "en", possessiveDeterminer = "her"))

    private val colorStore by lazy { ProfileColorStore(temporaryFolder.root) }
    private val pronounStore by lazy { ProfilePronounStore(temporaryFolder.root, MoshiProvider.providesMoshi()) }

    private fun cacheForAccount() = ExtendedProfileCache(mockk(relaxed = true), mockk(relaxed = true), colorStore, pronounStore)

    @Test
    fun `clearing one account's cache keeps the shared profile stores`() {
        val clearedAccount = cacheForAccount()
        val otherAccount = cacheForAccount()
        otherAccount.cacheColorPreference(alice, color)
        otherAccount.cachePronouns(alice, pronouns)

        clearedAccount.onClearCache(mockk(relaxed = true))

        ProfileColorStore(temporaryFolder.root).get(alice) shouldBeEqualTo color
        ProfilePronounStore(temporaryFolder.root, MoshiProvider.providesMoshi()).get(alice) shouldBeEqualTo pronouns
    }

    @Test
    fun `clearing the shared stores empties them for every account`() {
        val cache = cacheForAccount()
        cache.cacheColorPreference(alice, color)
        cache.cachePronouns(alice, pronouns)

        cache.clearSharedStores()

        ProfileColorStore(temporaryFolder.root).get(alice).shouldBeNull()
        ProfilePronounStore(temporaryFolder.root, MoshiProvider.providesMoshi()).get(alice).shouldBeNull()
    }
}
