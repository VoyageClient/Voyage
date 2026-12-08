/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.profile

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.SessionLifecycleObserver
import org.matrix.android.sdk.api.session.profile.ColorPreference
import org.matrix.android.sdk.api.session.profile.ProfileKeys
import org.matrix.android.sdk.api.session.profile.ProfileOverrides
import org.matrix.android.sdk.api.session.profile.Pronoun
import org.matrix.android.sdk.api.session.profile.UserBio
import org.matrix.android.sdk.api.session.profile.UserStatus
import org.matrix.android.sdk.api.session.room.model.message.MessageFormat
import org.matrix.android.sdk.api.util.JsonDict
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.api.util.Optional
import org.matrix.android.sdk.internal.session.SessionScope
import org.matrix.android.sdk.internal.task.TaskExecutor
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

// Stable key preferred over unstable.
internal fun JsonDict.profileBannerUrl(): String? {
    return (this[ProfileKeys.BANNER_URL] as? String)
            ?: (this[ProfileKeys.BANNER_URL_UNSTABLE] as? String)
}

internal fun JsonDict.profileTimezone(): String? {
    return (this[ProfileKeys.TIMEZONE] as? String)
            ?: (this[ProfileKeys.TIMEZONE_UNSTABLE] as? String)
}

internal fun JsonDict.profilePronouns(): List<Pronoun>? {
    val raw = (this[ProfileKeys.PRONOUNS] as? List<*>)
            ?: (this[ProfileKeys.PRONOUNS_UNSTABLE] as? List<*>)
            ?: return null
    return raw.mapNotNull { entry ->
        val map = entry as? Map<*, *> ?: return@mapNotNull null
        val summary = map["summary"] as? String ?: return@mapNotNull null
        Pronoun(
                summary = summary,
                language = map["language"] as? String,
                subject = map["subject"] as? String,
                objectForm = map["object"] as? String,
                possessiveDeterminer = map["possessive_determiner"] as? String,
                possessivePronoun = map["possessive_pronoun"] as? String,
                reflexive = map["reflexive"] as? String,
                grammaticalGender = (map["grammatical_gender"] as? String)?.lowercase(),
        )
    }
}

internal fun JsonDict.profileColorPreference(): ColorPreference? = ColorPreference.fromProfileFields(this)

internal fun JsonDict.profileStatus(): UserStatus? {
    val fromObject = (this[ProfileKeys.STATUS] as? Map<*, *>)
            ?: (this[ProfileKeys.STATUS_UNSTABLE] as? Map<*, *>)
    if (fromObject != null) {
        val text = fromObject["text"] as? String
        val emoji = fromObject["emoji"] as? String
        return UserStatus(text = text.orEmpty(), emoji = emoji.orEmpty()).takeIf { !it.isEmpty() }
    }
    val commet = this[ProfileKeys.STATUS_COMMET] as? String ?: return null
    return UserStatus(text = commet).takeIf { !it.isEmpty() }
}

internal fun JsonDict.profileBio(): UserBio? {
    val extensible = (this[ProfileKeys.BIOGRAPHY] as? Map<*, *>)
            ?: (this[ProfileKeys.BIOGRAPHY_UNSTABLE] as? Map<*, *>)
    if (extensible != null) {
        val representations = (extensible["m.text"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        val html = representations.firstOrNull { it["mimetype"] == MimeTypes.Html }?.get("body") as? String
        val plain = representations.firstOrNull { it["mimetype"] == null || it["mimetype"] == MimeTypes.PlainText }
                ?.get("body") as? String
        // A bio carrying only HTML still has to render, so fall back to it as the plain body.
        return UserBio(body = plain ?: html.orEmpty(), formattedBody = html).takeIf { !it.isEmpty() }
    }
    (this[ProfileKeys.BIOGRAPHY_SABLE] as? String)?.let { sable ->
        UserBio(body = sable).takeIf { !it.isEmpty() }?.let { return it }
    }
    val commet = this[ProfileKeys.BIOGRAPHY_COMMET] as? Map<*, *> ?: return null
    val html = (commet["formatted_body"] as? String)?.takeIf { commet["format"] == MessageFormat.FORMAT_MATRIX_HTML }
    val body = commet["body"] as? String
    return UserBio(body = body ?: html.orEmpty(), formattedBody = html).takeIf { !it.isEmpty() }
}

/** Serialize a status into the per-key JSON shapes each profile field expects. */
internal fun UserStatus.toProfileValues(): Map<String, Any> {
    // MSC4426 requires both fields, so an emoji-less status still carries an empty one.
    val msc = mapOf("text" to text, "emoji" to emoji)
    return mapOf(
            ProfileKeys.STATUS to msc,
            ProfileKeys.STATUS_UNSTABLE to msc,
            ProfileKeys.STATUS_COMMET to display(),
    )
}

internal fun UserBio.toProfileValues(): Map<String, Any> {
    // Richest first, as MSC1767 orders representations.
    val representations = buildList {
        if (!formattedBody.isNullOrBlank()) add(mapOf("body" to formattedBody, "mimetype" to MimeTypes.Html))
        add(mapOf("body" to body))
    }
    val msc = mapOf("m.text" to representations)
    return mapOf(
            ProfileKeys.BIOGRAPHY to msc,
            ProfileKeys.BIOGRAPHY_UNSTABLE to msc,
            ProfileKeys.BIOGRAPHY_COMMET to mapOf("body" to body),
    )
}

/** Serialize a pronoun list into the MSC4247 JSON array shape for a PUT. */
internal fun List<Pronoun>.toProfileValue(): List<Map<String, Any>> {
    return map { pronoun ->
        buildMap {
            put("summary", pronoun.summary)
            put("language", pronoun.language ?: "en")
            pronoun.subject?.let { put("subject", it) }
            pronoun.objectForm?.let { put("object", it) }
            pronoun.possessiveDeterminer?.let { put("possessive_determiner", it) }
            pronoun.possessivePronoun?.let { put("possessive_pronoun", it) }
            pronoun.reflexive?.let { put("reflexive", it) }
            pronoun.grammaticalGender?.let { put("grammatical_gender", it) }
        }
    }
}

/**
 * Per-session cache of the MSC4133 extended profile fields (time zone, pronouns, banner,
 * status, biography). Pronouns also have a disk cache, so UIs seed synchronously from here and
 * gendered timeline notices read it best-effort. A cache miss triggers a single background fetch
 * that fills in on the next rebind.
 */
@SessionScope
internal class ExtendedProfileCache @Inject constructor(
        private val taskExecutor: TaskExecutor,
        private val getProfileInfoTask: GetProfileInfoTask,
        private val profileColorStore: ProfileColorStore,
        private val profilePronounStore: ProfilePronounStore,
) : SessionLifecycleObserver {

    // The last full field dict seen per user, so MSC4429/MSC4262 field-level deltas can be merged
    // into it and the parsed values re-derived.
    private val rawProfiles = ConcurrentHashMap<String, Map<String, Any>>()
    private val pronounsCache = ConcurrentHashMap<String, List<Pronoun>>()
    private val timezoneCache = ConcurrentHashMap<String, Optional<String>>()
    private val bannerUrlCache = ConcurrentHashMap<String, Optional<String>>()
    private val statusCache = ConcurrentHashMap<String, Optional<UserStatus>>()
    private val bioCache = ConcurrentHashMap<String, Optional<UserBio>>()
    private val colorCache = ConcurrentHashMap<String, Optional<ColorPreference>>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    // Users whose full field dict we hold (vs. only MSC4429 deltas), and when a fetch last failed so
    // it can be retried instead of the failure being cached for the whole session.
    private val fullProfiles = ConcurrentHashMap.newKeySet<String>()
    private val failedFetchAt = ConcurrentHashMap<String, Long>()

    // Emits a userId once its pronouns become known, so UIs already showing the neutral fallback
    // (e.g. timeline "changed their avatar") can rebuild with the gendered wording.
    private val pronounsUpdates = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val pronounsUpdateFlow: SharedFlow<String> = pronounsUpdates.asSharedFlow()

    // Emits a userId once their profile has been fetched, whatever it turned out to hold. A screen which
    // read the cache before the fetch landed — a profile opened for the first time — would otherwise show
    // nothing until it is opened again.
    private val profileUpdates = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val profileUpdateFlow: SharedFlow<String> = profileUpdates.asSharedFlow()

    // Emits a userId whenever the color they should be drawn with may have changed (profile or room
    // member), so open timelines can rebind that sender's items.
    private val colorUpdates = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val colorUpdateFlow: SharedFlow<String> = colorUpdates.asSharedFlow()

    // Servers whose profile lookup ran out of time, so the next open of a profile there reveals what is
    // known instead of waiting on them again. Re-probed after [UNREACHABLE_RETRY_MS] in case they return.
    private val unreachableServers = ConcurrentHashMap<String, Long>()

    fun markServerUnreachable(userId: String) {
        userId.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { unreachableServers[it] = System.currentTimeMillis() }
    }

    fun isServerUnreachable(userId: String): Boolean {
        val server = userId.substringAfter(':', "").takeIf { it.isNotEmpty() } ?: return false
        val markedAt = unreachableServers[server] ?: return false
        if (System.currentTimeMillis() - markedAt < UNREACHABLE_RETRY_MS) return true
        unreachableServers.remove(server)
        return false
    }

    // A sync delta alone leaves a partial entry (no displayname, say); callers want the whole profile.
    fun getCachedProfile(userId: String): Map<String, Any>? =
            rawProfiles[userId]?.takeIf { userId in fullProfiles }?.let { ProfileOverrides.mergedOver(userId, it) }

    fun getRawProfile(userId: String): Map<String, Any>? = rawProfiles[userId]

    fun getCachedPronouns(userId: String): List<Pronoun>? {
        val keys = setOf(ProfileKeys.PRONOUNS, ProfileKeys.PRONOUNS_UNSTABLE)
        if (hasOverride(userId, keys)) return resolvedProfile(userId).profilePronouns()
        pronounsCache[userId]?.let { return it }
        return profilePronounStore.get(userId)?.also { prefetch(userId) }
    }

    fun getCachedTimezone(userId: String): String? {
        val keys = setOf(ProfileKeys.TIMEZONE, ProfileKeys.TIMEZONE_UNSTABLE)
        return if (hasOverride(userId, keys)) resolvedProfile(userId).profileTimezone() else timezoneCache[userId]?.getOrNull()
    }

    fun getCachedBannerUrl(userId: String): String? {
        val keys = setOf(ProfileKeys.BANNER_URL, ProfileKeys.BANNER_URL_UNSTABLE)
        val fallback = bannerUrlCache[userId]?.getOrNull()
        return if (hasOverride(userId, keys)) ProfileOverrides.mediaOr(userId, keys.toList(), fallback)?.url else fallback
    }

    fun cacheBannerUrl(userId: String, bannerUrl: String?) {
        bannerUrlCache[userId] = Optional.from(bannerUrl)
    }

    fun getCachedStatus(userId: String): UserStatus? {
        val keys = setOf(ProfileKeys.STATUS, ProfileKeys.STATUS_UNSTABLE, ProfileKeys.STATUS_COMMET)
        return if (hasOverride(userId, keys)) resolvedProfile(userId).profileStatus() else statusCache[userId]?.getOrNull()
    }

    fun getCachedBio(userId: String): UserBio? =
            if (hasOverride(userId, ProfileKeys.ALL_BIOGRAPHY_KEYS)) resolvedProfile(userId).profileBio() else bioCache[userId]?.getOrNull()

    fun getCachedColorPreference(userId: String): ColorPreference? = if (hasOverride(userId, ProfileKeys.COLOR_KEYS)) {
        resolvedProfile(userId).profileColorPreference()
    } else {
        getCachedOwnColorPreference(userId)
    }

    fun getCachedOwnColorPreference(userId: String): ColorPreference? =
            colorCache[userId]?.getOrNull() ?: profileColorStore.get(userId)

    private fun hasOverride(userId: String, keys: Set<String>): Boolean =
            ProfileOverrides.fieldsFor(userId)?.let { fields -> keys.any { it in fields } } == true

    private fun resolvedProfile(userId: String): JsonDict =
            ProfileOverrides.mergedOver(userId, rawProfiles[userId].orEmpty())

    fun notifyOverridesChanged(userIds: Collection<String>) {
        userIds.forEach { userId ->
            profileUpdates.tryEmit(userId)
            pronounsUpdates.tryEmit(userId)
            colorUpdates.tryEmit(userId)
        }
    }

    fun cacheColorPreference(userId: String, color: ColorPreference?) {
        val updated = Optional.from(color?.takeIf { !it.isEmpty() })
        val changed = colorCache.put(userId, updated) != updated
        // Written through whatever the outcome: a color the user has since cleared has to stop being
        // restored from disk on the next start.
        profileColorStore.put(userId, updated.getOrNull())
        if (changed) colorUpdates.tryEmit(userId)
    }

    fun clearColorPreferences() {
        colorCache.clear()
        profileColorStore.clear()
    }

    fun notifyColorChanged(userId: String) {
        colorUpdates.tryEmit(userId)
    }

    fun cacheStatus(userId: String, status: UserStatus?) {
        statusCache[userId] = Optional.from(status?.takeIf { !it.isEmpty() })
    }

    fun cacheBio(userId: String, bio: UserBio?) {
        bioCache[userId] = Optional.from(bio?.takeIf { !it.isEmpty() })
    }

    fun cachePronouns(userId: String, pronouns: List<Pronoun>?) {
        val updated = pronouns.orEmpty()
        val previous = pronounsCache.put(userId, updated) ?: profilePronounStore.get(userId)
        profilePronounStore.put(userId, updated)
        if (previous.orEmpty() != updated) pronounsUpdates.tryEmit(userId)
    }

    fun cacheTimezone(userId: String, timezone: String?) {
        timezoneCache[userId] = Optional.from(timezone)
    }

    fun cacheFromProfile(userId: String, dict: JsonDict) {
        rawProfiles[userId] = dict
        fullProfiles.add(userId)
        failedFetchAt.remove(userId)
        cachePronouns(userId, dict.profilePronouns())
        cacheTimezone(userId, dict.profileTimezone())
        cacheBannerUrl(userId, dict.profileBannerUrl())
        cacheStatus(userId, dict.profileStatus())
        cacheBio(userId, dict.profileBio())
        cacheColorPreference(userId, dict.profileColorPreference())
        profileUpdates.tryEmit(userId)
    }

    /**
     * Applies a MSC4429/MSC4262 delta: each entry replaces that field outright, and a null value
     * removes it. Fields not mentioned keep their previous value.
     */
    fun applyProfileUpdates(userId: String, updates: Map<String, Any?>) {
        if (updates.isEmpty()) return
        val merged = rawProfiles[userId].orEmpty().toMutableMap()
        updates.forEach { (field, value) ->
            if (value == null) merged.remove(field) else merged[field] = value
        }
        if (userId in fullProfiles) {
            cacheFromProfile(userId, merged)
        } else {
            // Without a full baseline, fields absent from the delta are unknown, not cleared: caching
            // them as absent would also stop the lazy full fetch from ever running for this user.
            rawProfiles[userId] = merged
            val keys = updates.keys
            if (ProfileKeys.PRONOUNS in keys || ProfileKeys.PRONOUNS_UNSTABLE in keys) cachePronouns(userId, merged.profilePronouns())
            if (ProfileKeys.TIMEZONE in keys || ProfileKeys.TIMEZONE_UNSTABLE in keys) cacheTimezone(userId, merged.profileTimezone())
            if (ProfileKeys.BANNER_URL in keys || ProfileKeys.BANNER_URL_UNSTABLE in keys) cacheBannerUrl(userId, merged.profileBannerUrl())
            if (ProfileKeys.STATUS in keys || ProfileKeys.STATUS_UNSTABLE in keys || ProfileKeys.STATUS_COMMET in keys) {
                cacheStatus(userId, merged.profileStatus())
            }
            if (keys.any { it in ProfileKeys.ALL_BIOGRAPHY_KEYS }) {
                cacheBio(userId, merged.profileBio())
            }
            if (keys.any { it in ProfileKeys.COLOR_KEYS }) {
                cacheColorPreference(userId, merged.profileColorPreference())
            }
            profileUpdates.tryEmit(userId)
        }
    }

    override fun onSessionStarted(session: Session) {
        taskExecutor.executorScope.launch {
            profileColorStore.ensureLoaded()
            profilePronounStore.ensureLoaded()
        }
    }

    // Not done in onClearCache: these stores are shared by every account and that clears only one.
    fun clearSharedStores() {
        profileColorStore.clear()
        profilePronounStore.clear()
    }

    /** Keep shared disk profile fields when forgetting a session profile: other accounts may still share that user. */
    fun forget(userId: String) {
        rawProfiles.remove(userId)
        fullProfiles.remove(userId)
        failedFetchAt.remove(userId)
        pronounsCache.remove(userId)
        timezoneCache.remove(userId)
        bannerUrlCache.remove(userId)
        statusCache.remove(userId)
        bioCache.remove(userId)
        colorCache.remove(userId)
    }

    fun prefetch(userId: String) {
        val failedAt = failedFetchAt[userId]
        if (failedAt != null) {
            if (System.currentTimeMillis() - failedAt < FAILED_FETCH_RETRY_MS) return
        } else {
            if (pronounsCache.containsKey(userId) && timezoneCache.containsKey(userId) && colorCache.containsKey(userId)) return
        }
        if (!inFlight.add(userId)) return
        taskExecutor.executorScope.launch {
            try {
                val dict = tryOrNull {
                    getProfileInfoTask.execute(GetProfileInfoTask.Params(userId, storeInDatabase = false))
                }
                if (dict != null) {
                    cacheFromProfile(userId, dict)
                } else {
                    // Cache the negative result so we don't hammer a failing/absent profile, but keep
                    // the failure timestamp so it can be retried later rather than staying colorless
                    // for the whole session.
                    failedFetchAt[userId] = System.currentTimeMillis()
                    cacheTimezone(userId, null)
                    cacheBannerUrl(userId, null)
                    cacheStatus(userId, null)
                    cacheBio(userId, null)
                    cacheColorPreference(userId, null)
                }
            } finally {
                inFlight.remove(userId)
            }
        }
    }

    private companion object {
        private const val FAILED_FETCH_RETRY_MS = 5 * 60_000L

        // Long enough that opening profile after profile on a dead server costs one wait rather than one
        // each, short enough that a server which comes back is picked up without restarting the app.
        private const val UNREACHABLE_RETRY_MS = 10 * 60_000L
    }
}
