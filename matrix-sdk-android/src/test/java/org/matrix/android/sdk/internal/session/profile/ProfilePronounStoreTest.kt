/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.profile

import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.android.sdk.api.session.profile.Pronoun
import org.matrix.android.sdk.internal.di.MoshiProvider

class ProfilePronounStoreTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun storeFor() = ProfilePronounStore(temporaryFolder.root.resolve("files"), MoshiProvider.providesMoshi())

    @Test
    fun `pronouns and their grammatical forms survive a restart`() {
        val pronouns = listOf(
                Pronoun("she/her", "en", "she", "her", "her", "hers", "herself", "feminine"),
                Pronoun("they/them", null, "they", "them", "their", "theirs", "themselves", "neuter"),
        )
        storeFor().put("@alice:example.org", pronouns)

        storeFor().get("@alice:example.org") shouldBeEqualTo pronouns
    }

    @Test
    fun `a cleared pronoun entry is not restored`() {
        val store = storeFor()
        store.put("@alice:example.org", listOf(Pronoun("he/him", "en", possessiveDeterminer = "his")))
        store.put("@alice:example.org", emptyList())

        storeFor().get("@alice:example.org").shouldBeNull()
    }

    @Test
    fun `a corrupt file does not prevent later entries being stored`() {
        val file = temporaryFolder.root.resolve("files/profile_pronouns.z")
        temporaryFolder.root.resolve("files").mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        val store = storeFor()
        store.get("@alice:example.org").shouldBeNull()

        store.put("@bob:example.org", listOf(Pronoun("she/her", "en", possessiveDeterminer = "her")))

        storeFor().get("@bob:example.org") shouldBeEqualTo listOf(Pronoun("she/her", "en", possessiveDeterminer = "her"))
    }
}
