/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.profile

import com.squareup.moshi.Moshi
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.profile.ProfileKeys
import org.matrix.android.sdk.api.session.profile.Pronoun
import org.matrix.android.sdk.api.util.JSON_DICT_PARAMETERIZED_TYPE
import org.matrix.android.sdk.api.util.JsonDict
import org.matrix.android.sdk.internal.di.FilesDirectory
import org.matrix.android.sdk.internal.di.MatrixScope
import java.io.File
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.inject.Inject

@MatrixScope
internal class ProfilePronounStore @Inject constructor(
        @FilesDirectory private val filesDirectory: File,
        moshi: Moshi,
) {

    private val file by lazy { File(filesDirectory, FILE_NAME) }
    private val adapter = moshi.adapter<JsonDict>(JSON_DICT_PARAMETERIZED_TYPE)
    private val entries = object : LinkedHashMap<String, List<Pronoun>>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pronoun>>) = size > MAX_ENTRIES
    }
    private var loaded = false

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        tryOrNull {
            file.takeIf { it.exists() }
                    ?.inputStream()
                    ?.use { input -> InflaterInputStream(input).bufferedReader().use { it.readLines() } }
                    ?.forEach { line ->
                        val dict = tryOrNull { adapter.fromJson(line) } ?: return@forEach
                        val userId = dict[USER_ID] as? String ?: return@forEach
                        val pronouns = dict.profilePronouns()?.takeIf { it.isNotEmpty() } ?: return@forEach
                        entries[userId] = pronouns
                    }
        }
    }

    @Synchronized
    fun get(userId: String): List<Pronoun>? {
        ensureLoaded()
        return entries[userId]
    }

    @Synchronized
    fun put(userId: String, pronouns: List<Pronoun>?) {
        ensureLoaded()
        val kept = pronouns?.takeIf { it.isNotEmpty() }
        if (kept == null) {
            if (entries.remove(userId) != null) persist()
        } else if (entries.put(userId, kept) != kept) {
            persist()
        }
    }

    @Synchronized
    fun clear() {
        ensureLoaded()
        entries.clear()
        tryOrNull { file.delete() }
    }

    private fun persist() {
        tryOrNull {
            filesDirectory.mkdirs()
            val text = entries.entries.joinToString("\n") { (userId, pronouns) ->
                val values = pronouns.map { pronoun ->
                    buildMap<String, Any> {
                        put("summary", pronoun.summary)
                        pronoun.language?.let { put("language", it) }
                        pronoun.subject?.let { put("subject", it) }
                        pronoun.objectForm?.let { put("object", it) }
                        pronoun.possessiveDeterminer?.let { put("possessive_determiner", it) }
                        pronoun.possessivePronoun?.let { put("possessive_pronoun", it) }
                        pronoun.reflexive?.let { put("reflexive", it) }
                        pronoun.grammaticalGender?.let { put("grammatical_gender", it) }
                    }
                }
                adapter.toJson(mapOf(USER_ID to userId, ProfileKeys.PRONOUNS to values))
            }
            val deflater = Deflater(Deflater.BEST_COMPRESSION)
            try {
                file.outputStream().use { out ->
                    DeflaterOutputStream(out, deflater).use { it.write(text.toByteArray()) }
                }
            } finally {
                deflater.end()
            }
        }
    }

    private companion object {
        private const val FILE_NAME = "profile_pronouns.z"
        private const val MAX_ENTRIES = 1024
        private const val USER_ID = "user_id"
    }
}
