/*
 * Copyright 2018-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */
package im.vector.app.features.settings

import android.content.Context
import android.content.SharedPreferences
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.BoolRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import de.spiritcroc.matrixsdk.StaticScSdkHelper
import im.vector.app.core.di.DefaultPreferences
import im.vector.app.core.linkify.VectorAutoLinkPatterns
import im.vector.app.core.resources.BuildMeta
import im.vector.app.core.ui.colorpicker.ColorPalette
import im.vector.app.core.ui.views.RoomBadgeConfig
import im.vector.app.core.utils.DeviceCapabilities
import im.vector.app.features.VectorFeatures
import im.vector.app.features.attachments.preview.CompressionMedia
import im.vector.app.features.attachments.preview.CompressionProfile
import im.vector.app.features.attachments.preview.CompressionSettings
import im.vector.app.features.home.ShortcutsHandler
import im.vector.app.features.home.avatar.DefaultAvatarStyle
import im.vector.app.features.home.avatar.effect.AvatarEffect
import im.vector.app.features.homeserver.ServerUrlsRepository
import im.vector.app.features.html.highlight.CodePalette
import im.vector.app.features.reactions.data.EmojiDataSource
import im.vector.app.features.settings.gradients.CustomGradient
import im.vector.app.features.settings.useragent.UserAgentSettings
import im.vector.app.features.themes.BubbleThemeUtils
import im.vector.app.features.themes.ThemeUtils
import im.vector.lib.core.utils.compat.use
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import org.json.JSONObject
import org.matrix.android.sdk.api.MatrixPatterns
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.settings.LinkPreviewSource
import timber.log.Timber
import javax.inject.Inject

/**
 * Shape an avatar is drawn in. [storageKey] is what lands in the preference, so entries may be
 * reordered or renamed freely; the first three keys predate the rest and must not change.
 */
enum class AvatarShape(val storageKey: String, @StringRes val titleRes: Int, val effect: AvatarEffect? = null) {
    CIRCLE("circle", CommonStrings.settings_avatar_shape_circle),
    ROUNDED("rounded", CommonStrings.settings_avatar_shape_rounded),
    SQUARE("square", CommonStrings.settings_avatar_shape_square),
    TRIANGLE("triangle", CommonStrings.settings_avatar_shape_triangle),
    SEMICIRCLE("semicircle", CommonStrings.settings_avatar_shape_semicircle),
    OVAL("oval", CommonStrings.settings_avatar_shape_oval),
    RHOMBUS("rhombus", CommonStrings.settings_avatar_shape_rhombus),
    PENTAGON("pentagon", CommonStrings.settings_avatar_shape_pentagon),
    HEXAGON("hexagon", CommonStrings.settings_avatar_shape_hexagon),
    HEPTAGON("heptagon", CommonStrings.settings_avatar_shape_heptagon),
    OCTAGON("octagon", CommonStrings.settings_avatar_shape_octagon),
    NONAGON("nonagon", CommonStrings.settings_avatar_shape_nonagon),
    DECAGON("decagon", CommonStrings.settings_avatar_shape_decagon),

    SPIN_360("spin360", CommonStrings.avatar_effect_spin_360, AvatarEffect.SPIN_360),
    SPIN_360_THICK("spin360thick", CommonStrings.avatar_effect_spin_360_thick, AvatarEffect.SPIN_360_THICK),
    SPIN_180("spin180", CommonStrings.avatar_effect_spin_180, AvatarEffect.SPIN_180),
    SPIN_CW("spincw", CommonStrings.avatar_effect_spin_cw, AvatarEffect.SPIN_CW),
    SPIN_CCW("spinccw", CommonStrings.avatar_effect_spin_ccw, AvatarEffect.SPIN_CCW),
    FRONT_FLIP("frontflip", CommonStrings.avatar_effect_front_flip, AvatarEffect.FRONT_FLIP),
    ROCKING("rocking", CommonStrings.avatar_effect_rocking, AvatarEffect.ROCKING),
    FIGURE_EIGHT("figureeight", CommonStrings.avatar_effect_figure_eight, AvatarEffect.FIGURE_EIGHT),
    RANDOM_ROTATIONS("randomrotations", CommonStrings.avatar_effect_random_rotations, AvatarEffect.RANDOM_ROTATIONS),

    CUBE("cube", CommonStrings.avatar_effect_cube, AvatarEffect.CUBE),
    CUBE_WOBBLY("cubewobbly", CommonStrings.avatar_effect_cube_wobbly, AvatarEffect.CUBE_WOBBLY),
    CUBE_DIAGONAL("cubediagonal", CommonStrings.avatar_effect_cube_diagonal, AvatarEffect.CUBE_DIAGONAL),
    PHOTO_CUBE("photocube", CommonStrings.avatar_effect_photo_cube, AvatarEffect.PHOTO_CUBE),
    SPHERE("sphere", CommonStrings.avatar_effect_sphere, AvatarEffect.SPHERE),
    SPHERE_LOW_POLY("spherelowpoly", CommonStrings.avatar_effect_sphere_low_poly, AvatarEffect.SPHERE_LOW_POLY),
    SPHERE_INSIDE("sphereinside", CommonStrings.avatar_effect_sphere_inside, AvatarEffect.SPHERE_INSIDE),
    PYRAMID("pyramid", CommonStrings.avatar_effect_pyramid, AvatarEffect.PYRAMID),
    DONUT("donut", CommonStrings.avatar_effect_donut, AvatarEffect.DONUT),
    DODECAHEDRON("dodecahedron", CommonStrings.avatar_effect_dodecahedron, AvatarEffect.DODECAHEDRON),
    TETRAHEDRON("tetrahedron", CommonStrings.avatar_effect_tetrahedron, AvatarEffect.TETRAHEDRON),

    WAVE_VERTICAL("wavevertical", CommonStrings.avatar_effect_wave_vertical, AvatarEffect.WAVE_VERTICAL),
    WAVE_HORIZONTAL("wavehorizontal", CommonStrings.avatar_effect_wave_horizontal, AvatarEffect.WAVE_HORIZONTAL),
    SWIRL("swirl", CommonStrings.avatar_effect_swirl, AvatarEffect.SWIRL),
    WOBBLE("wobble", CommonStrings.avatar_effect_wobble, AvatarEffect.WOBBLE),
    TREMBLE("tremble", CommonStrings.avatar_effect_tremble, AvatarEffect.TREMBLE),
    SQUISHY("squishy", CommonStrings.avatar_effect_squishy, AvatarEffect.SQUISHY),
    LENS_DISTORT("lensdistort", CommonStrings.avatar_effect_lens_distort, AvatarEffect.LENS_DISTORT),
    SHOCKWAVE("shockwave", CommonStrings.avatar_effect_shockwave, AvatarEffect.SHOCKWAVE),
    BALLOON("balloon", CommonStrings.avatar_effect_balloon, AvatarEffect.BALLOON),
    HEARTBEAT("heartbeat", CommonStrings.avatar_effect_heartbeat, AvatarEffect.HEARTBEAT),
    FLOAT("float", CommonStrings.avatar_effect_float, AvatarEffect.FLOAT),
    ZOOM("zoom", CommonStrings.avatar_effect_zoom, AvatarEffect.ZOOM),
    ZOOM_TILTED("zoomtilted", CommonStrings.avatar_effect_zoom_tilted, AvatarEffect.ZOOM_TILTED),
    DVD_BOUNCE("dvdbounce", CommonStrings.avatar_effect_dvd_bounce, AvatarEffect.DVD_BOUNCE),
    BLINK("blink", CommonStrings.avatar_effect_blink, AvatarEffect.BLINK);

    val isAnimated: Boolean get() = effect != null

    companion object {
        val STATIC = values().filter { !it.isAnimated }

        /**
         * Empty on hardware that cannot afford to rasterise a shape per avatar per frame, where the
         * animated shapes are not offered at all rather than offered and disappointing.
         */
        val ANIMATED = if (DeviceCapabilities.isLowPerformanceHardware) emptyList() else values().filter { it.isAnimated }

        fun of(storageKey: String?) = values().firstOrNull { it.storageKey == storageKey } ?: CIRCLE
    }
}

class VectorPreferences @Inject constructor(
        private val context: Context,
        private val buildMeta: BuildMeta,
        private val vectorFeatures: VectorFeatures,
        @DefaultPreferences
        private val defaultPrefs: SharedPreferences,
) : StaticScSdkHelper.ScSdkPreferenceProvider {

    companion object {
        const val SETTINGS_HELP_PREFERENCE_KEY = "SETTINGS_HELP_PREFERENCE_KEY"
        const val SETTINGS_CHANGE_PASSWORD_PREFERENCE_KEY = "SETTINGS_CHANGE_PASSWORD_PREFERENCE_KEY"
        const val SETTINGS_VERSION_PREFERENCE_KEY = "SETTINGS_VERSION_PREFERENCE_KEY"
        const val SETTINGS_SDK_VERSION_PREFERENCE_KEY = "SETTINGS_SDK_VERSION_PREFERENCE_KEY"
        const val SETTINGS_CRYPTO_VERSION_PREFERENCE_KEY = "SETTINGS_CRYPTO_VERSION_PREFERENCE_KEY"
        const val SETTINGS_LOGGED_IN_PREFERENCE_KEY = "SETTINGS_LOGGED_IN_PREFERENCE_KEY"
        const val SETTINGS_HOME_SERVER_PREFERENCE_KEY = "SETTINGS_HOME_SERVER_PREFERENCE_KEY"
        const val SETTINGS_IDENTITY_SERVER_PREFERENCE_KEY = "SETTINGS_IDENTITY_SERVER_PREFERENCE_KEY"
        const val SETTINGS_DISCOVERY_PREFERENCE_KEY = "SETTINGS_DISCOVERY_PREFERENCE_KEY"
        const val SETTINGS_EMAILS_AND_PHONE_NUMBERS_PREFERENCE_KEY = "SETTINGS_EMAILS_AND_PHONE_NUMBERS_PREFERENCE_KEY"
        const val SETTINGS_EXTERNAL_ACCOUNT_MANAGEMENT_KEY = "SETTINGS_EXTERNAL_ACCOUNT_MANAGEMENT_KEY"

        const val SETTINGS_CLEAR_CACHE_PREFERENCE_KEY = "SETTINGS_CLEAR_CACHE_PREFERENCE_KEY"
        const val SETTINGS_SERVER_ADMIN_PREFERENCE_KEY = "SETTINGS_SERVER_ADMIN_PREFERENCE_KEY"
        const val SETTINGS_CLEAR_MEDIA_CACHE_PREFERENCE_KEY = "SETTINGS_CLEAR_MEDIA_CACHE_PREFERENCE_KEY"
        const val SETTINGS_USER_SETTINGS_PREFERENCE_KEY = "SETTINGS_USER_SETTINGS_PREFERENCE_KEY"
        const val SETTINGS_CONTACT_PREFERENCE_KEYS = "SETTINGS_CONTACT_PREFERENCE_KEYS"
        const val SETTINGS_NOTIFICATIONS_TARGETS_PREFERENCE_KEY = "SETTINGS_NOTIFICATIONS_TARGETS_PREFERENCE_KEY"
        const val SETTINGS_NOTIFICATIONS_TARGET_DIVIDER_PREFERENCE_KEY = "SETTINGS_NOTIFICATIONS_TARGET_DIVIDER_PREFERENCE_KEY"
        const val SETTINGS_FDROID_BACKGROUND_SYNC_MODE = "SETTINGS_FDROID_BACKGROUND_SYNC_MODE"
        const val SETTINGS_BACKGROUND_SYNC_PREFERENCE_KEY = "SETTINGS_BACKGROUND_SYNC_PREFERENCE_KEY"
        const val SETTINGS_BACKGROUND_SYNC_DIVIDER_PREFERENCE_KEY = "SETTINGS_BACKGROUND_SYNC_DIVIDER_PREFERENCE_KEY"
        const val SETTINGS_LABS_PREFERENCE_KEY = "SETTINGS_LABS_PREFERENCE_KEY"
        const val SETTINGS_LABS_NEW_APP_LAYOUT_KEY = "SETTINGS_LABS_NEW_APP_LAYOUT_KEY"
        const val SETTINGS_SCROLL_ANIMATION_KEY = "SETTINGS_SCROLL_ANIMATION_KEY"
        const val SETTINGS_LABS_ENABLE_PER_MESSAGE_PROFILES = "SETTINGS_LABS_ENABLE_PER_MESSAGE_PROFILES"
        const val SETTINGS_LABS_DEFERRED_DM_KEY = "SETTINGS_LABS_DEFERRED_DM_KEY"
        const val SETTINGS_TIMELINE_LINE_WRAP_KEY = "SETTINGS_TIMELINE_LINE_WRAP_KEY"
        const val SETTINGS_CODE_PALETTE_KEY = "SETTINGS_CODE_PALETTE_KEY"
        const val SETTINGS_SHOW_PINNED_MESSAGES_BANNER_KEY = "SETTINGS_SHOW_PINNED_MESSAGES_BANNER_KEY"
        const val SETTINGS_SHOW_FLOATING_DATE_HEADER_KEY = "SETTINGS_SHOW_FLOATING_DATE_HEADER_KEY"
        const val SETTINGS_QUICK_REACTIONS_KEY = "SETTINGS_QUICK_REACTIONS_KEY"
        const val SETTINGS_COMPACT_QUICK_REACTIONS_KEY = "SETTINGS_COMPACT_QUICK_REACTIONS_KEY"
        private const val SETTINGS_QUICK_REACTIONS_SYNCED_KEY = "SETTINGS_QUICK_REACTIONS_SYNCED_KEY"
        const val SETTINGS_OPEN_CHATS_AT_FIRST_UNREAD = "SETTINGS_OPEN_CHATS_AT_FIRST_UNREAD"
        const val SETTINGS_SPACE_MEMBERS_IN_SPACE_ROOMS = "SETTINGS_SPACE_MEMBERS_IN_SPACE_ROOMS"
        const val SETTINGS_SINGLE_OVERVIEW = "SETTINGS_SINGLE_OVERVIEW"
        const val SETTINGS_JUMP_TO_BOTTOM_ON_SEND = "SETTINGS_JUMP_TO_BOTTOM_ON_SEND"
        const val SETTINGS_JUMP_BACK_TO_REPLY_SOURCE = "SETTINGS_JUMP_BACK_TO_REPLY_SOURCE"
        const val SETTINGS_JUMP_BACK_REPLY_CHAIN = "SETTINGS_JUMP_BACK_REPLY_CHAIN"
        private const val SETTINGS_COLLAPSED_ROOM_SECTIONS = "SETTINGS_COLLAPSED_ROOM_SECTIONS"
        const val SETTINGS_CRYPTOGRAPHY_PREFERENCE_KEY = "SETTINGS_CRYPTOGRAPHY_PREFERENCE_KEY"
        const val SETTINGS_CRYPTOGRAPHY_DIVIDER_PREFERENCE_KEY = "SETTINGS_CRYPTOGRAPHY_DIVIDER_PREFERENCE_KEY"
        const val SETTINGS_CRYPTOGRAPHY_MANAGE_PREFERENCE_KEY = "SETTINGS_CRYPTOGRAPHY_MANAGE_PREFERENCE_KEY"
        const val SETTINGS_CRYPTOGRAPHY_MANAGE_DIVIDER_PREFERENCE_KEY = "SETTINGS_CRYPTOGRAPHY_MANAGE_DIVIDER_PREFERENCE_KEY"
        const val SETTINGS_ROOM_SETTINGS_LABS_END_TO_END_PREFERENCE_KEY = "SETTINGS_ROOM_SETTINGS_LABS_END_TO_END_PREFERENCE_KEY"
        const val SETTINGS_ROOM_SETTINGS_LABS_END_TO_END_IS_ACTIVE_PREFERENCE_KEY = "SETTINGS_ROOM_SETTINGS_LABS_END_TO_END_IS_ACTIVE_PREFERENCE_KEY"
        const val SETTINGS_ENCRYPTION_CROSS_SIGNING_PREFERENCE_KEY = "SETTINGS_ENCRYPTION_CROSS_SIGNING_PREFERENCE_KEY"
        const val SETTINGS_ENCRYPTION_EXPORT_E2E_ROOM_KEYS_PREFERENCE_KEY = "SETTINGS_ENCRYPTION_EXPORT_E2E_ROOM_KEYS_PREFERENCE_KEY"
        const val SETTINGS_ENCRYPTION_IMPORT_E2E_ROOM_KEYS_PREFERENCE_KEY = "SETTINGS_ENCRYPTION_IMPORT_E2E_ROOM_KEYS_PREFERENCE_KEY"
        const val SETTINGS_ENCRYPTION_NEVER_SENT_TO_PREFERENCE_KEY = "SETTINGS_ENCRYPTION_NEVER_SENT_TO_PREFERENCE_KEY"
        const val SETTINGS_SHOW_DEVICES_LIST_PREFERENCE_KEY = "SETTINGS_SHOW_DEVICES_LIST_PREFERENCE_KEY"
        const val SETTINGS_ALLOW_INTEGRATIONS_KEY = "SETTINGS_ALLOW_INTEGRATIONS_KEY"
        const val SETTINGS_INTEGRATION_MANAGER_UI_URL_KEY = "SETTINGS_INTEGRATION_MANAGER_UI_URL_KEY"
        const val SETTINGS_SECURE_MESSAGE_RECOVERY_PREFERENCE_KEY = "SETTINGS_SECURE_MESSAGE_RECOVERY_PREFERENCE_KEY"
        const val SETTINGS_PERSISTED_SPACE_BACKSTACK = "SETTINGS_PERSISTED_SPACE_BACKSTACK"
        const val SETTINGS_SECURITY_INCOGNITO_KEYBOARD_PREFERENCE_KEY = "SETTINGS_SECURITY_INCOGNITO_KEYBOARD_PREFERENCE_KEY"
        const val SETTINGS_SEARCH_ENCRYPTED_ROOMS_PREFERENCE_KEY = "SETTINGS_SEARCH_ENCRYPTED_ROOMS_PREFERENCE_KEY"
        const val SETTINGS_SEARCH_UNENCRYPTED_ON_SERVER_PREFERENCE_KEY = "SETTINGS_SEARCH_UNENCRYPTED_ON_SERVER_PREFERENCE_KEY"

        const val SETTINGS_CRYPTOGRAPHY_HS_ADMIN_DISABLED_E2E_DEFAULT = "SETTINGS_CRYPTOGRAPHY_HS_ADMIN_DISABLED_E2E_DEFAULT"
//        const val SETTINGS_SECURE_BACKUP_RESET_PREFERENCE_KEY = "SETTINGS_SECURE_BACKUP_RESET_PREFERENCE_KEY"

        // user
        const val SETTINGS_PROFILE_PICTURE_PREFERENCE_KEY = "SETTINGS_PROFILE_PICTURE_PREFERENCE_KEY"
        const val SETTINGS_PROFILE_BANNER_PREFERENCE_KEY = "SETTINGS_PROFILE_BANNER_PREFERENCE_KEY"

        // contacts
        const val SETTINGS_CONTACTS_PHONEBOOK_COUNTRY_PREFERENCE_KEY = "SETTINGS_CONTACTS_PHONEBOOK_COUNTRY_PREFERENCE_KEY"

        // interface
        const val SETTINGS_INTERFACE_LANGUAGE_PREFERENCE_KEY = "SETTINGS_INTERFACE_LANGUAGE_PREFERENCE_KEY"
        const val SETTINGS_INTERFACE_TEXT_SIZE_KEY = "SETTINGS_INTERFACE_TEXT_SIZE_KEY"
        const val SETTINGS_OVERRIDE_DM_DISPLAY_KEY = "SETTINGS_OVERRIDE_DM_DISPLAY_KEY"
        const val SETTINGS_SHOW_URL_PREVIEW_KEY = "SETTINGS_SHOW_URL_PREVIEW_KEY"

        // Also read by the SDK, see DefaultLightweightSettingsStorage.
        const val SETTINGS_LINK_PREVIEW_ENCRYPTED_KEY = "SETTINGS_LINK_PREVIEW_ENCRYPTED_KEY"
        const val SETTINGS_LINK_PREVIEW_UNENCRYPTED_KEY = "SETTINGS_LINK_PREVIEW_UNENCRYPTED_KEY"
        const val SETTINGS_LINK_PREVIEW_SOURCE_KEY = "SETTINGS_LINK_PREVIEW_SOURCE_KEY"
        private const val SETTINGS_SEND_READ_RECEIPT_KEY = "SETTINGS_SEND_READ_RECEIPT_KEY"
        private const val SETTINGS_SEND_TYPING_NOTIF_KEY = "SETTINGS_SEND_TYPING_NOTIF_KEY"
        private const val SETTINGS_ENABLE_MARKDOWN_KEY = "SETTINGS_ENABLE_MARKDOWN_KEY"
        private const val SETTINGS_PREVENT_UNINTENDED_MARKDOWN_KEY = "SETTINGS_PREVENT_UNINTENDED_MARKDOWN_KEY"
        private const val SETTINGS_ENABLE_RICH_TEXT_FORMATTING_KEY = "SETTINGS_ENABLE_RICH_TEXT_FORMATTING_KEY"
        private const val SETTINGS_ENABLE_SED_REPLACEMENT_KEY = "SETTINGS_ENABLE_SED_REPLACEMENT_KEY"
        private const val SETTINGS_LINKIFY_MSC_REFERENCES_KEY = "SETTINGS_LINKIFY_MSC_REFERENCES_KEY"
        private const val SETTINGS_MSC_LINK_SERVICE_KEY = "SETTINGS_MSC_LINK_SERVICE_KEY"
        private const val SETTINGS_CUSTOM_GRADIENTS_KEY = "SETTINGS_CUSTOM_GRADIENTS"
        private const val SETTINGS_SHOW_MESSAGE_TIMESTAMPS_KEY = "SETTINGS_SHOW_MESSAGE_TIMESTAMPS_KEY"
        private const val SETTINGS_SHOW_TIMESTAMP_ON_EVERY_MESSAGE_KEY = "SETTINGS_SHOW_TIMESTAMP_ON_EVERY_MESSAGE_KEY"
        private const val SETTINGS_12_24_TIMESTAMPS_KEY = "SETTINGS_12_24_TIMESTAMPS_KEY"
        private const val SETTINGS_SHOW_READ_RECEIPTS_KEY = "SETTINGS_SHOW_READ_RECEIPTS_KEY"
        private const val SETTINGS_SHOW_REDACTED_KEY = "SETTINGS_SHOW_REDACTED_KEY"
        private const val SETTINGS_SKIP_REDACTION_CONFIRMATION_KEY = "SETTINGS_SKIP_REDACTION_CONFIRMATION_KEY"
        private const val SETTINGS_REVEAL_UNDISCLOSED_POLL_RESULTS_KEY = "SETTINGS_REVEAL_UNDISCLOSED_POLL_RESULTS_KEY"
        private const val SETTINGS_AUTO_DISMISS_JUMP_TO_UNREAD_KEY = "SETTINGS_AUTO_DISMISS_JUMP_TO_UNREAD_KEY"
        private const val SETTINGS_HIDE_KEY_BACKUP_SHIELD_KEY = "SETTINGS_HIDE_KEY_BACKUP_SHIELD_KEY"
        private const val SETTINGS_HIDE_ENCRYPTION_WARNING_SHIELD_KEY = "SETTINGS_HIDE_ENCRYPTION_WARNING_SHIELD_KEY"
        const val SETTINGS_HIDE_IDENTITY_CHANGE_BANNER_KEY = "SETTINGS_HIDE_IDENTITY_CHANGE_BANNER_KEY"
        private const val SETTINGS_SHOW_ROOM_MEMBER_STATE_EVENTS_KEY = "SETTINGS_SHOW_ROOM_MEMBER_STATE_EVENTS_KEY"
        private const val SETTINGS_SHOW_JOIN_LEAVE_MESSAGES_KEY = "SETTINGS_SHOW_JOIN_LEAVE_MESSAGES_KEY"
        private const val SETTINGS_SHOW_AVATAR_DISPLAY_NAME_CHANGES_MESSAGES_KEY = "SETTINGS_SHOW_AVATAR_DISPLAY_NAME_CHANGES_MESSAGES_KEY"
        private const val SETTINGS_SHOW_ACL_EVENTS_KEY = "SETTINGS_SHOW_ACL_EVENTS_KEY"
        private const val SETTINGS_SHOW_ROOM_SETTINGS_EVENTS_KEY = "SETTINGS_SHOW_ROOM_SETTINGS_EVENTS_KEY"
        private const val SETTINGS_SHOW_REACTIONS_KEY = "SETTINGS_SHOW_REACTIONS_KEY"
        private const val SETTINGS_ANIMATE_REACTION_CHANGES_KEY = "SETTINGS_ANIMATE_REACTION_CHANGES_KEY"
        private const val SETTINGS_SHOW_MESSAGE_MARKERS_KEY = "SETTINGS_SHOW_MESSAGE_MARKERS_KEY"
        private const val SETTINGS_VIBRATE_ON_MENTION_KEY = "SETTINGS_VIBRATE_ON_MENTION_KEY"
        private const val SETTINGS_SEND_MESSAGE_WITH_ENTER = "SETTINGS_SEND_MESSAGE_WITH_ENTER"
        private const val SETTINGS_SHOW_EMOJI_KEYBOARD = "SETTINGS_SHOW_EMOJI_KEYBOARD"
        private const val SETTINGS_CLASSIC_COMPOSER = "SETTINGS_CLASSIC_COMPOSER"
        private const val SETTINGS_COMPACT_REPLIES_EDITS = "SETTINGS_COMPACT_REPLIES_EDITS"
        private const val SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_KEY = "SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_KEY"
        private const val SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_MODE_KEY = "SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_MODE_KEY"
        private const val SETTINGS_STRIP_MEDIA_METADATA_KEY = "SETTINGS_STRIP_MEDIA_METADATA_KEY"
        private const val SETTINGS_STRIP_MEDIA_METADATA_MODE_KEY = "SETTINGS_STRIP_MEDIA_METADATA_MODE_KEY"
        private const val SETTINGS_RENDER_BLOCKQUOTES_AS_GREENTEXT = "SETTINGS_RENDER_BLOCKQUOTES_AS_GREENTEXT"
        const val SETTINGS_PEOPLE_COLOR_PALETTE_KEY = "SETTINGS_PEOPLE_COLOR_PALETTE_KEY"
        const val SETTINGS_ROOM_COLOR_PALETTE_KEY = "SETTINGS_ROOM_COLOR_PALETTE_KEY"
        const val SETTINGS_SHOW_OTHERS_PROFILE_COLORS_KEY = "SETTINGS_SHOW_OTHERS_PROFILE_COLORS_KEY"
        const val SETTINGS_READABLE_NAME_COLORS_KEY = "SETTINGS_READABLE_NAME_COLORS_KEY"
        const val SETTINGS_PEOPLE_AVATAR_STYLE_KEY = "SETTINGS_PEOPLE_AVATAR_STYLE_KEY"
        const val SETTINGS_ROOM_AVATAR_STYLE_KEY = "SETTINGS_ROOM_AVATAR_STYLE_KEY"
        private const val SETTINGS_LAST_CROSS_SIGNING_STATE_KEY_PREFIX = "SETTINGS_LAST_CROSS_SIGNING_STATE_KEY_"
        const val SETTINGS_PERFORMANCE_MODE_KEY = "SETTINGS_PERFORMANCE_MODE_KEY"
        private const val SETTINGS_PERFORMANCE_MODE_BACKUP_PREFIX = "SETTINGS_PERFORMANCE_MODE_BACKUP_"
        const val SETTINGS_USE_TWEMOJI_KEY = "SETTINGS_USE_TWEMOJI_KEY"
        const val SETTINGS_USE_SYSTEM_EMOJI_FONT_KEY = "SETTINGS_USE_SYSTEM_EMOJI_FONT_KEY"
        private const val SETTINGS_IMAGE_EDITOR_SNAP_TO_CENTER_KEY = "SETTINGS_IMAGE_EDITOR_SNAP_TO_CENTER_KEY"
        private const val SETTINGS_IMAGE_EDITOR_BRUSH_SIZE_KEY = "SETTINGS_IMAGE_EDITOR_BRUSH_SIZE_KEY"
        const val SETTINGS_CUSTOM_EMOJI_FONT_KEY = "SETTINGS_CUSTOM_EMOJI_FONT_KEY"
        const val SETTINGS_CUSTOM_EMOJI_FONT_NAME_KEY = "SETTINGS_CUSTOM_EMOJI_FONT_NAME_KEY"
        private const val SETTINGS_TELEGRAM_BOT_TOKEN_KEY = "SETTINGS_TELEGRAM_BOT_TOKEN_KEY"
        const val SETTINGS_PRESENCE_USER_ALWAYS_APPEARS_OFFLINE = "SETTINGS_PRESENCE_USER_ALWAYS_APPEARS_OFFLINE"
        const val SETTINGS_AUTOPLAY_ANIMATED_IMAGES = "SETTINGS_AUTOPLAY_ANIMATED_IMAGES"
        const val SETTINGS_LOOP_VIDEOS_KEY = "SETTINGS_LOOP_VIDEOS_KEY"
        const val SETTINGS_LOOP_AUDIO_KEY = "SETTINGS_LOOP_AUDIO_KEY"
        const val SETTINGS_LOOP_VOICE_MESSAGES_KEY = "SETTINGS_LOOP_VOICE_MESSAGES_KEY"
        const val SETTINGS_AVATAR_SHAPE_KEY = "SETTINGS_AVATAR_SHAPE_KEY"
        const val SETTINGS_MEDIA_PREVIEW_KEY = "SETTINGS_MEDIA_PREVIEW_KEY"
        const val SETTINGS_MEDIA_PREVIEW_SOLID_KEY = "SETTINGS_MEDIA_PREVIEW_SOLID_KEY"
        const val SETTINGS_HIDE_AVATARS_KEY = "SETTINGS_HIDE_AVATARS_KEY"
        const val SETTINGS_HIDE_INVITE_AVATARS_KEY = "SETTINGS_HIDE_INVITE_AVATARS_KEY"
        const val SETTINGS_ROOM_ENCRYPTION_BADGE_KEY = "SETTINGS_ROOM_ENCRYPTION_BADGE_KEY"
        const val SETTINGS_ROOM_PUBLIC_BADGE_KEY = "SETTINGS_ROOM_PUBLIC_BADGE_KEY"
        const val SETTINGS_ROOM_LIST_BADGES_KEY = "SETTINGS_ROOM_LIST_BADGES_KEY"
        private val ROOM_BADGE_KEYS = setOf(
                SETTINGS_ROOM_ENCRYPTION_BADGE_KEY,
                SETTINGS_ROOM_PUBLIC_BADGE_KEY,
                SETTINGS_ROOM_LIST_BADGES_KEY,
        )

        // MSC4380: server-side, mirrored from m.invite_permission_config rather than stored locally.
        const val SETTINGS_BLOCK_INVITES_KEY = "SETTINGS_BLOCK_INVITES_KEY"

        // MSC4278: whether this device has reconciled with m.media_preview_config at least once.
        private const val SETTINGS_MEDIA_PREVIEW_SYNCED_KEY = "SETTINGS_MEDIA_PREVIEW_SYNCED_KEY"
        private const val SETTINGS_ENABLE_DIRECT_SHARE = "SETTINGS_ENABLE_DIRECT_SHARE"
        private const val SETTINGS_ENABLE_APP_SHORTCUTS = "SETTINGS_ENABLE_APP_SHORTCUTS"
        private const val SETTINGS_ENABLE_EMOJI_AUTOCOMPLETE = "SETTINGS_ENABLE_EMOJI_AUTOCOMPLETE"
        private const val SETTINGS_ENABLE_VOICE_MESSAGE_BUTTON = "SETTINGS_ENABLE_VOICE_MESSAGE_BUTTON"
        private const val SETTINGS_PERF_LOGGING_ENABLED = "SETTINGS_PERF_LOGGING_ENABLED"

        // Room directory
        private const val SETTINGS_ROOM_DIRECTORY_SHOW_ALL_PUBLIC_ROOMS = "SETTINGS_ROOM_DIRECTORY_SHOW_ALL_PUBLIC_ROOMS"

        // Help
        private const val SETTINGS_SHOULD_SHOW_HELP_ON_ROOM_LIST_KEY = "SETTINGS_SHOULD_SHOW_HELP_ON_ROOM_LIST_KEY"

        // home
        private const val SETTINGS_PIN_UNREAD_MESSAGES_PREFERENCE_KEY = "SETTINGS_PIN_UNREAD_MESSAGES_PREFERENCE_KEY"
        private const val SETTINGS_PIN_MISSED_NOTIFICATIONS_PREFERENCE_KEY = "SETTINGS_PIN_MISSED_NOTIFICATIONS_PREFERENCE_KEY"

        // notifications
        const val SETTINGS_ENABLE_ALL_NOTIF_PREFERENCE_KEY = "SETTINGS_ENABLE_ALL_NOTIF_PREFERENCE_KEY"
        const val SETTINGS_ENABLE_THIS_DEVICE_PREFERENCE_KEY = "SETTINGS_ENABLE_THIS_DEVICE_PREFERENCE_KEY"
        const val SETTINGS_SHOW_UNREAD_COUNTER_KEY = "SETTINGS_SHOW_UNREAD_COUNTER_KEY"
        private const val SETTINGS_MENTIONS_SHOW_ROOM_KEY = "SETTINGS_MENTIONS_SHOW_ROOM_KEY"
        private const val SETTINGS_MENTIONS_SHOW_KEYWORDS_KEY = "SETTINGS_MENTIONS_SHOW_KEYWORDS_KEY"
        private const val SETTINGS_MENTIONS_EXCLUDE_DMS_KEY = "SETTINGS_MENTIONS_EXCLUDE_DMS_KEY"
        private const val SETTINGS_NOTIFICATION_PERMISSION_ASKED_KEY = "SETTINGS_NOTIFICATION_PERMISSION_ASKED_KEY"
        const val SETTINGS_EMAIL_NOTIFICATION_CATEGORY_PREFERENCE_KEY = "SETTINGS_EMAIL_NOTIFICATION_CATEGORY_PREFERENCE_KEY"

        //    public static final String SETTINGS_TURN_SCREEN_ON_PREFERENCE_KEY = "SETTINGS_TURN_SCREEN_ON_PREFERENCE_KEY";
        const val SETTINGS_SYSTEM_NOISY_NOTIFICATION_PREFERENCE_KEY = "SETTINGS_SYSTEM_NOISY_NOTIFICATION_PREFERENCE_KEY"
        const val SETTINGS_SYSTEM_SILENT_NOTIFICATION_PREFERENCE_KEY = "SETTINGS_SYSTEM_SILENT_NOTIFICATION_PREFERENCE_KEY"
        const val SETTINGS_NOTIFICATION_RINGTONE_PREFERENCE_KEY = "SETTINGS_NOTIFICATION_RINGTONE_PREFERENCE_KEY"
        const val SETTINGS_NOTIFICATION_RINGTONE_SELECTION_PREFERENCE_KEY = "SETTINGS_NOTIFICATION_RINGTONE_SELECTION_PREFERENCE_KEY"

        // media
        private const val COMPRESSION_PROFILE_PREFIX = "upload_compression_"
        private const val SETTINGS_COMPRESS_MEDIA_BY_DEFAULT_KEY = "SETTINGS_COMPRESS_MEDIA_BY_DEFAULT_KEY"

        // background sync
        const val SETTINGS_START_ON_BOOT_PREFERENCE_KEY = "SETTINGS_START_ON_BOOT_PREFERENCE_KEY"
        const val SETTINGS_ENABLE_BACKGROUND_SYNC_PREFERENCE_KEY = "SETTINGS_ENABLE_BACKGROUND_SYNC_PREFERENCE_KEY"
        const val SETTINGS_SET_SYNC_TIMEOUT_PREFERENCE_KEY = "SETTINGS_SET_SYNC_TIMEOUT_PREFERENCE_KEY"
        const val SETTINGS_SET_SYNC_DELAY_PREFERENCE_KEY = "SETTINGS_SET_SYNC_DELAY_PREFERENCE_KEY"

        // notification method
        const val SETTINGS_NOTIFICATION_METHOD_KEY = "SETTINGS_NOTIFICATION_METHOD_KEY"
        const val SETTINGS_PUSH_GATEWAY_KEY = "SETTINGS_PUSH_GATEWAY_KEY"

        // labs
        const val SETTINGS_LAZY_LOADING_PREFERENCE_KEY = "SETTINGS_LAZY_LOADING_PREFERENCE_KEY"
        const val SETTINGS_USER_REFUSED_LAZY_LOADING_PREFERENCE_KEY = "SETTINGS_USER_REFUSED_LAZY_LOADING_PREFERENCE_KEY"
        const val SETTINGS_DATA_SAVE_MODE_PREFERENCE_KEY = "SETTINGS_DATA_SAVE_MODE_PREFERENCE_KEY"
        private const val SETTINGS_ENABLE_SEND_VOICE_FEATURE_PREFERENCE_KEY = "SETTINGS_ENABLE_SEND_VOICE_FEATURE_PREFERENCE_KEY"

        const val SETTINGS_LOGGING_ENABLED_KEY = "SETTINGS_LOGGING_ENABLED_KEY"
        const val SETTINGS_PREF_SPACE_SHOW_ALL_ROOM_IN_HOME = "SETTINGS_PREF_SPACE_SHOW_ALL_ROOM_IN_HOME"

        /**
         * This is not preference, but category on preferences screen which contains [SETTINGS_PREF_SPACE_SHOW_ALL_ROOM_IN_HOME].
         * Needed to show/hide this category, depending on visibility of [SETTINGS_PREF_SPACE_SHOW_ALL_ROOM_IN_HOME]. */
        const val SETTINGS_PREF_SPACE_CATEGORY = "SETTINGS_PREF_SPACE_CATEGORY"

        private const val SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY = "SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY"
        const val SETTINGS_DEVELOPER_MODE_KEY_REQUEST_AUDIT_KEY = "SETTINGS_DEVELOPER_MODE_KEY_REQUEST_AUDIT_KEY"
        private const val SETTINGS_LABS_SHOW_HIDDEN_EVENTS_PREFERENCE_KEY = "SETTINGS_LABS_SHOW_HIDDEN_EVENTS_PREFERENCE_KEY"
        private const val SETTINGS_LABS_SHOW_HIDDEN_THREAD_EVENTS_PREFERENCE_KEY = "SETTINGS_LABS_SHOW_HIDDEN_THREAD_EVENTS_PREFERENCE_KEY"
        private const val SETTINGS_LABS_ENABLE_SWIPE_TO_REPLY = "SETTINGS_LABS_ENABLE_SWIPE_TO_REPLY"
        private const val SETTINGS_DEVELOPER_MODE_FAIL_FAST_PREFERENCE_KEY = "SETTINGS_DEVELOPER_MODE_FAIL_FAST_PREFERENCE_KEY"
        private const val SETTINGS_DEVELOPER_MODE_SHOW_INFO_ON_SCREEN_KEY = "SETTINGS_DEVELOPER_MODE_SHOW_INFO_ON_SCREEN_KEY"
        private const val SETTINGS_ENABLE_MEMORY_LEAK_ANALYSIS_KEY = "SETTINGS_ENABLE_MEMORY_LEAK_ANALYSIS_KEY"

        // SETTINGS_LABS_HIDE_TECHNICAL_E2E_ERRORS
        private const val SETTINGS_LABS_SHOW_COMPLETE_HISTORY_IN_ENCRYPTED_ROOM = "SETTINGS_LABS_SHOW_COMPLETE_HISTORY_IN_ENCRYPTED_ROOM"
        const val SETTINGS_LABS_UNREAD_NOTIFICATIONS_AS_TAB = "SETTINGS_LABS_UNREAD_NOTIFICATIONS_AS_TAB"
        const val SETTINGS_LABS_ENABLE_LATEX_MATHS = "SETTINGS_LABS_ENABLE_LATEX_MATHS"
        const val SETTINGS_LABS_SEND_MEDIA_GALLERIES = "SETTINGS_LABS_SEND_MEDIA_GALLERIES"
        const val SETTINGS_LABS_ENCRYPT_ACCOUNT_DATA = "SETTINGS_LABS_ENCRYPT_ACCOUNT_DATA"

        // Security
        const val SETTINGS_SECURITY_USE_FLAG_SECURE = "SETTINGS_SECURITY_USE_FLAG_SECURE"

        // Read by the SDK too (DefaultLightweightSettingsStorage).
        const val SETTINGS_SHADOW_BAN_DETECTION_KEY = "SETTINGS_SHADOW_BAN_DETECTION_KEY"

        const val SETTINGS_SECURITY_USE_PIN_CODE_FLAG = "SETTINGS_SECURITY_USE_PIN_CODE_FLAG"
        const val SETTINGS_SECURITY_CHANGE_PIN_CODE_FLAG = "SETTINGS_SECURITY_CHANGE_PIN_CODE_FLAG"
        const val SETTINGS_SECURITY_USE_BIOMETRICS_FLAG = "SETTINGS_SECURITY_USE_BIOMETRICS_FLAG"
        private const val SETTINGS_SECURITY_USE_GRACE_PERIOD_FLAG = "SETTINGS_SECURITY_USE_GRACE_PERIOD_FLAG"
        const val SETTINGS_SECURITY_USE_COMPLETE_NOTIFICATIONS_FLAG = "SETTINGS_SECURITY_USE_COMPLETE_NOTIFICATIONS_FLAG"

        // VPN protection
        const val SETTINGS_VPN_WARN_ON_LAUNCH_KEY = "SETTINGS_VPN_WARN_ON_LAUNCH_KEY"
        const val SETTINGS_VPN_CONFIRM_ACCOUNT_SWITCH_KEY = "SETTINGS_VPN_CONFIRM_ACCOUNT_SWITCH_KEY"
        const val SETTINGS_VPN_EXCLUDED_SESSION_IDS_KEY = "SETTINGS_VPN_EXCLUDED_SESSION_IDS_KEY"
        const val SETTINGS_VPN_OFF_ACKNOWLEDGED_KEY = "SETTINGS_VPN_OFF_ACKNOWLEDGED_KEY"
        const val SETTINGS_VPN_LAST_OBSERVED_ON_KEY = "SETTINGS_VPN_LAST_OBSERVED_ON_KEY"

        // New Session Manager
        const val SETTINGS_SESSION_MANAGER_SHOW_IP_ADDRESS = "SETTINGS_SESSION_MANAGER_SHOW_IP_ADDRESS"

        // other
        private const val DID_ASK_TO_IGNORE_BATTERY_OPTIMIZATIONS_KEY = "DID_ASK_TO_IGNORE_BATTERY_OPTIMIZATIONS_KEY"
        private const val DID_MIGRATE_TO_NOTIFICATION_REWORK = "DID_MIGRATE_TO_NOTIFICATION_REWORK"
        private const val DID_ASK_TO_USE_ANALYTICS_TRACKING_KEY = "DID_ASK_TO_USE_ANALYTICS_TRACKING_KEY"
        private const val SETTINGS_DISPLAY_ALL_EVENTS_KEY = "SETTINGS_DISPLAY_ALL_EVENTS_KEY"

        private const val TAKE_PHOTO_VIDEO_MODE = "TAKE_PHOTO_VIDEO_MODE"

        private const val SETTINGS_LABS_ENABLE_LIVE_LOCATION = "SETTINGS_LABS_ENABLE_LIVE_LOCATION"

        // This key will be used to identify clients with the old thread support enabled io.element.thread
        const val SETTINGS_LABS_ENABLE_THREAD_MESSAGES_OLD_CLIENTS = "SETTINGS_LABS_ENABLE_THREAD_MESSAGES"

        // This key will be used to identify clients with the new thread support enabled m.thread
        const val SETTINGS_LABS_ENABLE_THREAD_MESSAGES = "SETTINGS_LABS_ENABLE_THREAD_MESSAGES_FINAL"
        const val SETTINGS_LABS_THREAD_MESSAGES_CHANGED_BY_USER = "SETTINGS_LABS_THREAD_MESSAGES_CHANGED_BY_USER"
        const val SETTINGS_THREAD_MESSAGES_SYNCED = "SETTINGS_THREAD_MESSAGES_SYNCED"

        // This key will be used to enable user for displaying live user info or not.
        const val SETTINGS_TIMELINE_SHOW_LIVE_SENDER_INFO = "SETTINGS_TIMELINE_SHOW_LIVE_SENDER_INFO"

        const val SETTINGS_UNVERIFIED_SESSIONS_ALERT_LAST_SHOWN_MILLIS = "SETTINGS_UNVERIFIED_SESSIONS_ALERT_LAST_SHOWN_MILLIS_"
        const val SETTINGS_NEW_LOGIN_ALERT_SHOWN_FOR_DEVICE = "SETTINGS_NEW_LOGIN_ALERT_SHOWN_FOR_DEVICE_"

        // Possible values for TAKE_PHOTO_VIDEO_MODE
        const val TAKE_PHOTO_VIDEO_MODE_ALWAYS_ASK = 0
        const val TAKE_PHOTO_VIDEO_MODE_PHOTO = 1
        const val TAKE_PHOTO_VIDEO_MODE_VIDEO = 2

        const val HAD_EXISTING_LEGACY_DATA = "HAD_EXISTING_LEGACY_DATA"
        const val IS_ON_RUST_CRYPTO = "IS_ON_RUST_CRYPTO"
        // Background sync modes

        // some preferences keys must be kept after a logout
        private val mKeysToKeepAfterLogout = listOf(
                SETTINGS_COMPRESS_MEDIA_BY_DEFAULT_KEY,

                SETTINGS_SEND_READ_RECEIPT_KEY,
                SETTINGS_SEND_TYPING_NOTIF_KEY,
                SETTINGS_SHOW_MESSAGE_TIMESTAMPS_KEY,
                SETTINGS_SHOW_TIMESTAMP_ON_EVERY_MESSAGE_KEY,
                SETTINGS_12_24_TIMESTAMPS_KEY,
                SETTINGS_SHOW_READ_RECEIPTS_KEY,
                SETTINGS_SHOW_ROOM_MEMBER_STATE_EVENTS_KEY,
                SETTINGS_SHOW_JOIN_LEAVE_MESSAGES_KEY,
                SETTINGS_SHOW_AVATAR_DISPLAY_NAME_CHANGES_MESSAGES_KEY,
                SETTINGS_SHOW_ACL_EVENTS_KEY,
                SETTINGS_SHOW_REACTIONS_KEY,
                SETTINGS_ANIMATE_REACTION_CHANGES_KEY,
                SETTINGS_SHOW_MESSAGE_MARKERS_KEY,
                SETTINGS_SHOW_ROOM_SETTINGS_EVENTS_KEY,
                SETTINGS_SEND_MESSAGE_WITH_ENTER,
                SETTINGS_SHOW_EMOJI_KEYBOARD,
                SETTINGS_CLASSIC_COMPOSER,
                SETTINGS_COMPACT_REPLIES_EDITS,
                SETTINGS_ENABLE_SED_REPLACEMENT_KEY,

                SETTINGS_PIN_UNREAD_MESSAGES_PREFERENCE_KEY,
                SETTINGS_PIN_MISSED_NOTIFICATIONS_PREFERENCE_KEY,
                // Do not keep SETTINGS_LAZY_LOADING_PREFERENCE_KEY because the user may log in on a server which does not support lazy loading
                SETTINGS_DATA_SAVE_MODE_PREFERENCE_KEY,
                SETTINGS_START_ON_BOOT_PREFERENCE_KEY,
                SETTINGS_INTERFACE_TEXT_SIZE_KEY,
                SETTINGS_SCROLL_ANIMATION_KEY,
                SETTINGS_NOTIFICATION_RINGTONE_PREFERENCE_KEY,
                SETTINGS_NOTIFICATION_RINGTONE_SELECTION_PREFERENCE_KEY,

                SETTINGS_ROOM_SETTINGS_LABS_END_TO_END_PREFERENCE_KEY,
                SETTINGS_CONTACTS_PHONEBOOK_COUNTRY_PREFERENCE_KEY,
                SETTINGS_INTERFACE_LANGUAGE_PREFERENCE_KEY,
                SETTINGS_BACKGROUND_SYNC_PREFERENCE_KEY,
                SETTINGS_ENABLE_BACKGROUND_SYNC_PREFERENCE_KEY,
                SETTINGS_SET_SYNC_TIMEOUT_PREFERENCE_KEY,
                SETTINGS_SET_SYNC_DELAY_PREFERENCE_KEY,

                SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY,
                SETTINGS_LABS_SHOW_HIDDEN_EVENTS_PREFERENCE_KEY,
                SETTINGS_LABS_SHOW_HIDDEN_THREAD_EVENTS_PREFERENCE_KEY,
                SETTINGS_LOGGING_ENABLED_KEY,
                SETTINGS_DEVELOPER_MODE_FAIL_FAST_PREFERENCE_KEY,
                SETTINGS_ENABLE_MEMORY_LEAK_ANALYSIS_KEY,

                SETTINGS_SECURITY_USE_FLAG_SECURE,
                SETTINGS_SECURITY_INCOGNITO_KEYBOARD_PREFERENCE_KEY,
                SETTINGS_SHADOW_BAN_DETECTION_KEY,

                SETTINGS_VPN_WARN_ON_LAUNCH_KEY,
                SETTINGS_VPN_CONFIRM_ACCOUNT_SWITCH_KEY,
                SETTINGS_VPN_EXCLUDED_SESSION_IDS_KEY,
                SETTINGS_VPN_OFF_ACKNOWLEDGED_KEY,
                SETTINGS_VPN_LAST_OBSERVED_ON_KEY,

                ShortcutsHandler.SHARED_PREF_KEY,
        )
    }

    /**
     * Allow subscribing and unsubscribing to configuration changes. This is
     * particularly useful when you need to be notified of a configuration change
     * in a background service, e.g. for the P2P demos.
     */
    fun subscribeToChanges(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        defaultPrefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unsubscribeToChanges(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        defaultPrefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    /**
     * Clear the preferences.
     */
    fun clearPreferences() {
        val keysToKeep = HashSet(mKeysToKeepAfterLogout)

        // homeserver urls
        keysToKeep.add(ServerUrlsRepository.HOME_SERVER_URL_PREF)
        keysToKeep.add(ServerUrlsRepository.IDENTITY_SERVER_URL_PREF)

        // theme
        keysToKeep.add(ThemeUtils.APPLICATION_THEME_KEY)

        // get all the existing keys
        val keys = defaultPrefs.all.keys

        // remove the one to keep
        keys.removeAll(keysToKeep)
        // These preferences belong to the device across sign-ins.
        keys.removeAll { it.startsWith(UserAgentSettings.KEY_PREFIX) || it.startsWith(COMPRESSION_PROFILE_PREFIX) }

        defaultPrefs.edit {
            for (key in keys) {
                remove(key)
            }
        }
    }

    private fun getDefault(@BoolRes resId: Int) = context.resources.getBoolean(resId)

    /** A display-only preference; notification delivery and read state are unaffected. */
    fun showUnreadCounter(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_UNREAD_COUNTER_KEY, true)
    }

    fun mentionsShowRoomMentions(): Boolean = defaultPrefs.getBoolean(SETTINGS_MENTIONS_SHOW_ROOM_KEY, true)

    fun setMentionsShowRoomMentions(show: Boolean) = defaultPrefs.edit { putBoolean(SETTINGS_MENTIONS_SHOW_ROOM_KEY, show) }

    fun mentionsShowKeywords(): Boolean = defaultPrefs.getBoolean(SETTINGS_MENTIONS_SHOW_KEYWORDS_KEY, true)

    fun setMentionsShowKeywords(show: Boolean) = defaultPrefs.edit { putBoolean(SETTINGS_MENTIONS_SHOW_KEYWORDS_KEY, show) }

    fun mentionsExcludeDms(): Boolean = defaultPrefs.getBoolean(SETTINGS_MENTIONS_EXCLUDE_DMS_KEY, false)

    fun setMentionsExcludeDms(exclude: Boolean) = defaultPrefs.edit { putBoolean(SETTINGS_MENTIONS_EXCLUDE_DMS_KEY, exclude) }

    fun areNotificationEnabledForDevice(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_THIS_DEVICE_PREFERENCE_KEY, true)
    }

    /** Whether the POST_NOTIFICATIONS prompt has been put to the user since the permission was last held. */
    fun hasAskedForNotificationPermission(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_NOTIFICATION_PERMISSION_ASKED_KEY, false)
    }

    fun setNotificationPermissionAsked(asked: Boolean) {
        defaultPrefs.edit { putBoolean(SETTINGS_NOTIFICATION_PERMISSION_ASKED_KEY, asked) }
    }

    fun setNotificationEnabledForDevice(enabled: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_ENABLE_THIS_DEVICE_PREFERENCE_KEY, enabled)
        }
    }

    fun developerMode(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY, buildMeta.isDebug)
    }

    // Persisted rather than left to the getters' defaults so the settings switches, whose XML default
    // can't depend on the build type, and the SDK's own read of developer mode agree with them.
    fun seedBuildTypeDefaultsIfNeeded() {
        val unset = listOf(SETTINGS_DEVELOPER_MODE_PREFERENCE_KEY, SETTINGS_LOGGING_ENABLED_KEY).filterNot { defaultPrefs.contains(it) }
        if (unset.isNotEmpty()) {
            defaultPrefs.edit { unset.forEach { putBoolean(it, buildMeta.isDebug) } }
        }
    }

    fun developerShowDebugInfo(): Boolean {
        return developerMode() && defaultPrefs.getBoolean(SETTINGS_DEVELOPER_MODE_SHOW_INFO_ON_SCREEN_KEY, false)
    }

    fun shouldShowHiddenEvents(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.HIDDEN_EVENTS, roomId)
    }

    fun shouldShowHiddenThreadEvents(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.HIDDEN_THREAD_EVENTS, roomId)
    }

    fun messageSwipeBindings(roomId: String? = null): MessageSwipeBindings {
        val legacyReplyEnabled = defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_SWIPE_TO_REPLY, true)
        return MessageSwipeBindings(MessageSwipeSlot.values().associateWith { slot ->
            val fallback = if (!legacyReplyEnabled && slot in listOf(MessageSwipeSlot.LEFT, MessageSwipeSlot.LEFT_FAR)) {
                MessageSwipeAction.NONE
            } else slot.defaultAction
            val stored = defaultPrefs.getString(slot.preferenceKey, null)
            roomId?.let { getRoomMessageSwipeActionOverride(it, slot) }
                    ?: MessageSwipeAction.values().firstOrNull { it.name == stored } ?: fallback
        })
    }

    fun setMessageSwipeAction(slot: MessageSwipeSlot, action: MessageSwipeAction) {
        defaultPrefs.edit { putString(slot.preferenceKey, action.name) }
    }

    fun getRoomMessageSwipeActionOverride(roomId: String, slot: MessageSwipeSlot): MessageSwipeAction? {
        val stored = defaultPrefs.getString("${slot.preferenceKey}_$roomId", null)
        return MessageSwipeAction.values().firstOrNull { it.name == stored }
    }

    fun setRoomMessageSwipeActionOverride(roomId: String, slot: MessageSwipeSlot, action: MessageSwipeAction?) {
        defaultPrefs.edit {
            val key = "${slot.preferenceKey}_$roomId"
            if (action == null) remove(key) else putString(key, action.name)
        }
    }

    fun resetRoomMessageSwipeActions(roomId: String) {
        defaultPrefs.edit { MessageSwipeSlot.values().forEach { remove("${it.preferenceKey}_$roomId") } }
    }

    fun labShowCompleteHistoryInEncryptedRoom(): Boolean {
        return developerMode() && defaultPrefs.getBoolean(SETTINGS_LABS_SHOW_COMPLETE_HISTORY_IN_ENCRYPTED_ROOM, false)
    }

    fun isLoggingEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LOGGING_ENABLED_KEY, buildMeta.isDebug)
    }

    fun labAddNotificationTab(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_UNREAD_NOTIFICATIONS_AS_TAB, false)
    }

    fun latexMathsIsEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_LATEX_MATHS, true)
    }

    fun sendMediaGalleries(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_SEND_MEDIA_GALLERIES, false)
    }

    fun encryptAccountData(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENCRYPT_ACCOUNT_DATA, true)
    }

    fun renderBlockquotesAsGreentext(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_RENDER_BLOCKQUOTES_AS_GREENTEXT, false)
    }

    fun peopleColorPalette(): ColorPalette {
        val stored = defaultPrefs.getString(SETTINGS_PEOPLE_COLOR_PALETTE_KEY, null)
        return ColorPalette.values().firstOrNull { it.name == stored } ?: ColorPalette.LEGACY
    }

    fun setPeopleColorPalette(palette: ColorPalette) {
        defaultPrefs.edit { putString(SETTINGS_PEOPLE_COLOR_PALETTE_KEY, palette.name) }
    }

    fun roomColorPalette(): ColorPalette {
        val stored = defaultPrefs.getString(SETTINGS_ROOM_COLOR_PALETTE_KEY, null)
        return ColorPalette.values().firstOrNull { it.name == stored && it != ColorPalette.NONE } ?: ColorPalette.LEGACY
    }

    fun setRoomColorPalette(palette: ColorPalette) {
        defaultPrefs.edit { putString(SETTINGS_ROOM_COLOR_PALETTE_KEY, palette.name) }
    }

    fun peopleAvatarStyle(): DefaultAvatarStyle {
        return DefaultAvatarStyle.of(defaultPrefs.getString(SETTINGS_PEOPLE_AVATAR_STYLE_KEY, null), DefaultAvatarStyle.PEOPLE)
    }

    fun setPeopleAvatarStyle(style: DefaultAvatarStyle) {
        defaultPrefs.edit { putString(SETTINGS_PEOPLE_AVATAR_STYLE_KEY, style.name) }
    }

    fun roomAvatarStyle(): DefaultAvatarStyle {
        return DefaultAvatarStyle.of(defaultPrefs.getString(SETTINGS_ROOM_AVATAR_STYLE_KEY, null), DefaultAvatarStyle.ROOM)
    }

    fun setRoomAvatarStyle(style: DefaultAvatarStyle) {
        defaultPrefs.edit { putString(SETTINGS_ROOM_AVATAR_STYLE_KEY, style.name) }
    }

    fun showOthersProfileColors(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_OTHERS_PROFILE_COLORS_KEY, true)
    }

    fun correctNameColorContrast(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_READABLE_NAME_COLORS_KEY, true)
    }

    // The cross-signing state the security settings resolved last time, per account: reading it from the
    // crypto store takes ~250ms, which the row would otherwise spend blank.
    fun getLastCrossSigningState(userId: String): String? {
        return defaultPrefs.getString(SETTINGS_LAST_CROSS_SIGNING_STATE_KEY_PREFIX + userId, null)
    }

    fun setLastCrossSigningState(userId: String, state: String) {
        defaultPrefs.edit { putString(SETTINGS_LAST_CROSS_SIGNING_STATE_KEY_PREFIX + userId, state) }
    }

    // When on, the app drops CPU-heavy graphical effects (BlurHash placeholders, spoiler blur, animated
    // image corner clipping) in favour of cheaper routes. Defaults on for low-power hardware.
    fun isPerformanceModeEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_PERFORMANCE_MODE_KEY, DeviceCapabilities.isLowPerformanceHardware)
    }

    // Persist the hardware-derived default once so the settings toggle and the runtime mirror agree.
    fun seedPerformanceModeDefaultIfNeeded() {
        if (!defaultPrefs.contains(SETTINGS_PERFORMANCE_MODE_KEY)) {
            defaultPrefs.edit {
                putBoolean(SETTINGS_PERFORMANCE_MODE_KEY, DeviceCapabilities.isLowPerformanceHardware)
            }
        }
    }

    // The parameter exists because the settings toggle listener runs before the new value is persisted.
    fun applyPerformanceModeConstraints(performanceMode: Boolean = isPerformanceModeEnabled()) {
        val overrides = listOf(
                Triple(SETTINGS_AUTOPLAY_ANIMATED_IMAGES, autoplayAnimatedImages(), false),
                Triple(SETTINGS_SHOW_URL_PREVIEW_KEY, showUrlPreviews(), false),
                Triple(SETTINGS_MEDIA_PREVIEW_SOLID_KEY, useSolidColorForHiddenMedia(), true),
        )
        defaultPrefs.edit {
            overrides.forEach { (key, previousValue, forcedValue) ->
                val backupKey = SETTINGS_PERFORMANCE_MODE_BACKUP_PREFIX + key
                if (performanceMode) {
                    if (!defaultPrefs.contains(backupKey)) putBoolean(backupKey, previousValue)
                    putBoolean(key, forcedValue)
                } else if (defaultPrefs.contains(backupKey)) {
                    putBoolean(key, defaultPrefs.getBoolean(backupKey, previousValue))
                    remove(backupKey)
                }
            }
            val scrollBackupKey = SETTINGS_PERFORMANCE_MODE_BACKUP_PREFIX + SETTINGS_SCROLL_ANIMATION_KEY
            if (performanceMode) {
                if (!defaultPrefs.contains(scrollBackupKey)) putString(scrollBackupKey, scrollAnimationStyle())
                putString(SETTINGS_SCROLL_ANIMATION_KEY, "none")
            } else if (defaultPrefs.contains(scrollBackupKey)) {
                putString(SETTINGS_SCROLL_ANIMATION_KEY, defaultPrefs.getString(scrollBackupKey, "none"))
                remove(scrollBackupKey)
            }
        }
    }

    // Below KitKat there is no usable system emoji font and EmojiCompat is a no-op, so bundled
    // Twemoji sprites are the only way to show emoji and the toggle is forced on.
    fun useTwemoji(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT ||
                defaultPrefs.getBoolean(SETTINGS_USE_TWEMOJI_KEY, false)
    }

    // commit=true: the caller restarts the process right after, before an async apply() would flush.
    fun setUseTwemoji(enabled: Boolean) {
        defaultPrefs.edit(commit = true) {
            putBoolean(SETTINGS_USE_TWEMOJI_KEY, enabled)
        }
    }

    // When on, EmojiCompat/emoji2 is not applied at all, so the system emoji font (incl. a custom one)
    // is used. Forced off below KitKat (emoji2 is already a no-op and Twemoji is mandatory there), and
    // mutually exclusive with Twemoji.
    fun useSystemEmojiFont(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT &&
                defaultPrefs.getBoolean(SETTINGS_USE_SYSTEM_EMOJI_FONT_KEY, false)
    }

    fun setUseSystemEmojiFont(enabled: Boolean) {
        defaultPrefs.edit(commit = true) {
            putBoolean(SETTINGS_USE_SYSTEM_EMOJI_FONT_KEY, enabled)
        }
    }

    fun imageEditorSnapToCenter(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_IMAGE_EDITOR_SNAP_TO_CENTER_KEY, false)
    }

    fun setImageEditorSnapToCenter(enabled: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_IMAGE_EDITOR_SNAP_TO_CENTER_KEY, enabled)
        }
    }

    fun imageEditorBrushSizeDp(): Float = defaultPrefs.getFloat(SETTINGS_IMAGE_EDITOR_BRUSH_SIZE_KEY, 6f)

    fun setImageEditorBrushSizeDp(size: Float) = defaultPrefs.edit { putFloat(SETTINGS_IMAGE_EDITOR_BRUSH_SIZE_KEY, size) }

    // Display name of the imported custom emoji2 font, or null when the built-in font is in use.
    fun customEmojiFontName(): String? {
        return defaultPrefs.getString(SETTINGS_CUSTOM_EMOJI_FONT_NAME_KEY, null)
    }

    fun setCustomEmojiFontName(name: String?) {
        defaultPrefs.edit(commit = true) {
            if (name == null) remove(SETTINGS_CUSTOM_EMOJI_FONT_NAME_KEY) else putString(SETTINGS_CUSTOM_EMOJI_FONT_NAME_KEY, name)
        }
    }

    fun telegramBotToken(): String? = defaultPrefs.getString(SETTINGS_TELEGRAM_BOT_TOKEN_KEY, null)?.takeIf { it.isNotBlank() }

    fun setTelegramBotToken(token: String?) {
        defaultPrefs.edit(commit = true) {
            if (token.isNullOrBlank()) remove(SETTINGS_TELEGRAM_BOT_TOKEN_KEY) else putString(SETTINGS_TELEGRAM_BOT_TOKEN_KEY, token)
        }
    }

    fun failFast(): Boolean {
        return buildMeta.isDebug || (developerMode() && defaultPrefs.getBoolean(SETTINGS_DEVELOPER_MODE_FAIL_FAST_PREFERENCE_KEY, false))
    }

    fun enableMemoryLeakAnalysis(isEnabled: Boolean) {
        defaultPrefs.edit(commit = true) {
            putBoolean(SETTINGS_ENABLE_MEMORY_LEAK_ANALYSIS_KEY, isEnabled)
        }
    }

    fun isMemoryLeakAnalysisEnabled(): Boolean {
        return buildMeta.isDebug && defaultPrefs.getBoolean(SETTINGS_ENABLE_MEMORY_LEAK_ANALYSIS_KEY, false)
    }

    /**
     * Tells if we have already asked the user to disable battery optimisations on android >= M devices.
     *
     * @return true if it was already requested
     */
    fun didAskUserToIgnoreBatteryOptimizations(): Boolean {
        return defaultPrefs.getBoolean(DID_ASK_TO_IGNORE_BATTERY_OPTIMIZATIONS_KEY, false)
    }

    /**
     * Mark as requested the question to disable battery optimisations.
     */
    fun setDidAskUserToIgnoreBatteryOptimizations() {
        defaultPrefs.edit {
            putBoolean(DID_ASK_TO_IGNORE_BATTERY_OPTIMIZATIONS_KEY, true)
        }
    }

    fun didMigrateToNotificationRework(): Boolean {
        return defaultPrefs.getBoolean(DID_MIGRATE_TO_NOTIFICATION_REWORK, false)
    }

    fun setDidMigrateToNotificationRework() {
        defaultPrefs.edit {
            putBoolean(DID_MIGRATE_TO_NOTIFICATION_REWORK, true)
        }
    }

    /**
     * Tells if the timestamp must be displayed in 12h format.
     *
     * @return true if the time must be displayed in 12h format
     */
    fun displayTimeIn12hFormat(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_12_24_TIMESTAMPS_KEY, false)
    }

    enum class TimelineVisibilityRule(val preferenceKey: String, val defaultValue: Boolean) {
        REDACTED(SETTINGS_SHOW_REDACTED_KEY, true),
        MEMBERSHIP(SETTINGS_SHOW_JOIN_LEAVE_MESSAGES_KEY, true),
        ROOM_SETTINGS(SETTINGS_SHOW_ROOM_SETTINGS_EVENTS_KEY, true),
        PROFILE_CHANGES(SETTINGS_SHOW_AVATAR_DISPLAY_NAME_CHANGES_MESSAGES_KEY, true),
        ACL(SETTINGS_SHOW_ACL_EVENTS_KEY, false),
        REACTIONS(SETTINGS_SHOW_REACTIONS_KEY, false),
        MESSAGE_MARKERS(SETTINGS_SHOW_MESSAGE_MARKERS_KEY, true),
        HIDDEN_EVENTS(SETTINGS_LABS_SHOW_HIDDEN_EVENTS_PREFERENCE_KEY, false),
        HIDDEN_THREAD_EVENTS(SETTINGS_LABS_SHOW_HIDDEN_THREAD_EVENTS_PREFERENCE_KEY, false);

        val roomPreferenceKey: String get() = "SETTINGS_ROOM_TIMELINE_${name}_KEY"
    }

    fun getRoomTimelineVisibilityOverride(roomId: String, rule: TimelineVisibilityRule): Boolean? {
        val key = "${rule.preferenceKey}_$roomId"
        return if (defaultPrefs.contains(key)) defaultPrefs.getBoolean(key, rule.defaultValue) else null
    }

    fun setRoomTimelineVisibilityOverride(roomId: String, rule: TimelineVisibilityRule, value: Boolean?) {
        val key = "${rule.preferenceKey}_$roomId"
        defaultPrefs.edit {
            if (value == null) remove(key) else putBoolean(key, value)
        }
    }

    fun timelineVisibility(rule: TimelineVisibilityRule, roomId: String? = null): Boolean {
        val enabled = roomId?.let { getRoomTimelineVisibilityOverride(it, rule) }
                ?: defaultPrefs.getBoolean(rule.preferenceKey, rule.defaultValue)
        return when (rule) {
            TimelineVisibilityRule.HIDDEN_EVENTS -> developerMode() && enabled
            TimelineVisibilityRule.HIDDEN_THREAD_EVENTS -> shouldShowHiddenEvents(roomId) && enabled
            else -> enabled
        }
    }

    fun showMembershipEvents(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.MEMBERSHIP, roomId)
    }

    fun showAvatarDisplayNameChangeMessages(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.PROFILE_CHANGES, roomId)
    }

    fun showRoomSettingsEvents(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.ROOM_SETTINGS, roomId)
    }

    fun showAclEvents(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.ACL, roomId)
    }

    fun showReactions(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.REACTIONS, roomId)
    }

    fun animateReactionChanges(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ANIMATE_REACTION_CHANGES_KEY, true)
    }

    /** Whether "(edited)" and the translation-language label follow message bodies. */
    fun showMessageMarkers(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.MESSAGE_MARKERS, roomId)
    }

    /**
     * Tells if the send voice feature is enabled.
     *
     * @return true if the send voice feature is enabled.
     */
    fun isSendVoiceFeatureEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_SEND_VOICE_FEATURE_PREFERENCE_KEY, false)
    }

    /**
     * Show all rooms in room directory.
     */
    fun showAllPublicRooms(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ROOM_DIRECTORY_SHOW_ALL_PUBLIC_ROOMS, true)
    }

    fun compressionProfile(media: CompressionMedia): CompressionProfile {
        val prefix = "${COMPRESSION_PROFILE_PREFIX}${media.name}_"
        return CompressionProfile(
                defaultPrefs.getBoolean(prefix + "enabled", compressMediaByDefault()),
                CompressionSettings(
                        quality = defaultPrefs.getInt(prefix + "quality", -1).takeIf { it in 0..100 },
                        frameRate = defaultPrefs.getInt(prefix + "fps", 0).takeIf { it > 0 },
                        bitrate = defaultPrefs.getInt(prefix + "bitrate", 0).takeIf { it > 0 },
                        shortSide = defaultPrefs.getInt(prefix + "short_side", 0).takeIf { it > 0 },
                ),
        )
    }

    fun setCompressionProfile(media: CompressionMedia, profile: CompressionProfile) {
        val prefix = "${COMPRESSION_PROFILE_PREFIX}${media.name}_"
        defaultPrefs.edit {
            putBoolean(prefix + "enabled", profile.enabled)
            putInt(prefix + "quality", profile.settings.quality ?: -1)
            putInt(prefix + "fps", profile.settings.frameRate ?: 0)
            putInt(prefix + "bitrate", profile.settings.bitrate ?: 0)
            putInt(prefix + "short_side", profile.settings.shortSide ?: 0)
        }
    }

    /** Smaller files are sent as they are; 0 compresses any size. */
    fun compressionMinimumBytes(media: CompressionMedia): Long =
            defaultPrefs.getLong(media.uploadMedia.minimumSizeKey, media.uploadMedia.defaultMinimumBytes)

    fun setCompressionMinimumBytes(media: CompressionMedia, bytes: Long) {
        defaultPrefs.edit { putLong(media.uploadMedia.minimumSizeKey, bytes) }
    }

    fun isCompressionDefault(media: CompressionMedia): Boolean =
            compressionProfile(media) == CompressionProfile(compressMediaByDefault(), CompressionSettings()) &&
                    compressionMinimumBytes(media) == media.uploadMedia.defaultMinimumBytes

    fun resetCompression(media: CompressionMedia) {
        val prefix = "${COMPRESSION_PROFILE_PREFIX}${media.name}_"
        defaultPrefs.edit {
            listOf("enabled", "quality", "fps", "bitrate", "short_side").forEach { remove(prefix + it) }
            remove(media.uploadMedia.minimumSizeKey)
        }
    }

    private fun compressMediaByDefault(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_COMPRESS_MEDIA_BY_DEFAULT_KEY, true)
    }

    /**
     * Update the notification ringtone.
     *
     * @param uri the new notification ringtone, or null for no RingTone
     */
    fun setNotificationRingTone(uri: Uri?) {
        defaultPrefs.edit {
            var value = ""

            if (null != uri) {
                value = uri.toString()

                if (value.startsWith("file://")) {
                    // it should never happen
                    // else android.os.FileUriExposedException will be triggered.
                    // see https://github.com/element-hq/riot-android/issues/1725
                    return
                }
            }

            putString(SETTINGS_NOTIFICATION_RINGTONE_PREFERENCE_KEY, value)
        }
    }

    /**
     * Provides the selected notification ring tone.
     *
     * @return the selected ring tone or null for no RingTone
     */
    fun getNotificationRingTone(): Uri? {
        val url = defaultPrefs.getString(SETTINGS_NOTIFICATION_RINGTONE_PREFERENCE_KEY, null)

        // the user selects "None"
        if (url == "") {
            return null
        }

        var uri: Uri? = null

        // https://github.com/element-hq/riot-android/issues/1725
        if (null != url && !url.startsWith("file://")) {
            try {
                uri = Uri.parse(url)
            } catch (e: Exception) {
                Timber.e(e, "## getNotificationRingTone() : Uri.parse failed")
            }
        }

        if (null == uri) {
            uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }

        Timber.v("## getNotificationRingTone() returns $uri")
        return uri
    }

    /**
     * Provide the notification ringtone filename.
     *
     * @return the filename or null if "None" is selected
     */
    fun getNotificationRingToneName(): String? {
        val toneUri = getNotificationRingTone() ?: return null

        try {
            val proj = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME)
            return context.contentResolver.query(toneUri, proj, null, null, null)?.use {
                val columnIndex = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                it.moveToFirst()
                it.getString(columnIndex)
            }
        } catch (e: Exception) {
            Timber.e(e, "## getNotificationRingToneName() failed")
        }

        return null
    }

    /**
     * Enable or disable the lazy loading.
     *
     * @param newValue true to enable lazy loading, false to disable it
     */
    fun setUseLazyLoading(newValue: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_LAZY_LOADING_PREFERENCE_KEY, newValue)
        }
    }

    /**
     * Tells if the lazy loading is enabled.
     *
     * @return true if the lazy loading of room members is enabled
     */
    fun useLazyLoading(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LAZY_LOADING_PREFERENCE_KEY, false)
    }

    /**
     * User explicitly refuses the lazy loading.
     */
    fun setUserRefuseLazyLoading() {
        defaultPrefs.edit {
            putBoolean(SETTINGS_USER_REFUSED_LAZY_LOADING_PREFERENCE_KEY, true)
        }
    }

    /**
     * Tells if the user has explicitly refused the lazy loading.
     *
     * @return true if the user has explicitly refuse the lazy loading of room members
     */
    fun hasUserRefusedLazyLoading(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_USER_REFUSED_LAZY_LOADING_PREFERENCE_KEY, false)
    }

    /**
     * Tells if the data save mode is enabled.
     *
     * @return true if the data save mode is enabled
     */
    fun useDataSaveMode(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_DATA_SAVE_MODE_PREFERENCE_KEY, false)
    }

    /**
     * Tells if the application is started on boot.
     *
     * @return true if the application must be started on boot
     */
    fun autoStartOnBoot(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_START_ON_BOOT_PREFERENCE_KEY, true)
    }

    /**
     * Tells if the application is started on boot.
     *
     * @param value true to start the application on boot
     */
    fun setAutoStartOnBoot(value: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_START_ON_BOOT_PREFERENCE_KEY, value)
        }
    }

    /**
     * Fix some migration issues.
     */
    fun fixMigrationIssues() {
        // Nothing to do for the moment
    }

    /**
     * Tells if the markdown is enabled.
     *
     * @return true if the markdown is enabled
     */
    fun isMarkdownEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_MARKDOWN_KEY, true)
    }

    /**
     * Update the markdown enable status.
     *
     * @param isEnabled true to enable the markdown
     */
    fun setMarkdownEnabled(isEnabled: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_ENABLE_MARKDOWN_KEY, isEnabled)
        }
    }

    fun isSedReplacementEnabled(): Boolean =
            defaultPrefs.getBoolean(SETTINGS_ENABLE_SED_REPLACEMENT_KEY, true)

    /**
     * Tells if text formatting is enabled within the rich text editor.
     *
     * @return true if the text formatting is enabled
     */
    fun isTextFormattingEnabled(): Boolean =
            defaultPrefs.getBoolean(SETTINGS_ENABLE_RICH_TEXT_FORMATTING_KEY, true)

    /**
     * Update whether text formatting is enabled within the rich text editor.
     *
     * @param isEnabled true to enable the text formatting
     */
    fun setTextFormattingEnabled(isEnabled: Boolean) =
            defaultPrefs.edit {
                putBoolean(SETTINGS_ENABLE_RICH_TEXT_FORMATTING_KEY, isEnabled)
            }

    /**
     * Tells if the read receipts should be shown.
     *
     * @return true if the read receipts should be shown
     */
    fun showReadReceipts(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_READ_RECEIPTS_KEY, true)
    }

    /**
     * Tells if the redacted message should be shown.
     *
     * @return true if the redacted should be shown
     */
    fun showRedactedMessages(roomId: String? = null): Boolean {
        return timelineVisibility(TimelineVisibilityRule.REDACTED, roomId)
    }

    fun skipRedactionConfirmation(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SKIP_REDACTION_CONFIRMATION_KEY, false)
    }

    fun revealUndisclosedPollResults(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_REVEAL_UNDISCLOSED_POLL_RESULTS_KEY, false)
    }

    fun autoDismissJumpToUnread(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_AUTO_DISMISS_JUMP_TO_UNREAD_KEY, false)
    }

    fun hideKeyBackupShield(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_HIDE_KEY_BACKUP_SHIELD_KEY, false)
    }

    fun hideEncryptionWarningShield(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_HIDE_ENCRYPTION_WARNING_SHIELD_KEY, false)
    }

    fun hideIdentityChangeBanner(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_HIDE_IDENTITY_CHANGE_BANNER_KEY, false)
    }

    /**
     * Tells if the help on room list should be shown.
     *
     * @return true if the help on room list should be shown
     */
    fun shouldShowLongClickOnRoomHelp(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOULD_SHOW_HELP_ON_ROOM_LIST_KEY, true)
    }

    /**
     * Prevent help on room list to be shown again.
     */
    fun neverShowLongClickOnRoomHelpAgain() {
        defaultPrefs.edit {
            putBoolean(SETTINGS_SHOULD_SHOW_HELP_ON_ROOM_LIST_KEY, false)
        }
    }

    fun showMessageTimestamps(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_MESSAGE_TIMESTAMPS_KEY, true)
    }

    fun showTimestampOnEveryMessage(): Boolean {
        return showMessageTimestamps() && defaultPrefs.getBoolean(SETTINGS_SHOW_TIMESTAMP_ON_EVERY_MESSAGE_KEY, false)
    }

    /**
     * Tells if animated image attachments should automatically play their animation in the timeline.
     *
     * @return true if animated image attachments should automatically play their animation in the timeline
     */
    fun autoplayAnimatedImages(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_AUTOPLAY_ANIMATED_IMAGES, true)
    }

    /** Whether videos in the media viewer and attachment previewer restart when they finish. */
    fun loopVideos(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LOOP_VIDEOS_KEY, true)
    }

    fun loopAudio(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LOOP_AUDIO_KEY, true)
    }

    fun loopVoiceMessages(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LOOP_VOICE_MESSAGES_KEY, false)
    }

    /**
     * Shape applied to room/user/account avatars. Spaces always stay rounded squares.
     */
    fun avatarShape(): AvatarShape {
        val shape = AvatarShape.of(defaultPrefs.getString(SETTINGS_AVATAR_SHAPE_KEY, AvatarShape.CIRCLE.storageKey))
        // Keep the stored shape so temporary performance limits don't discard the user's choice.
        return if (shape.isAnimated && (isPerformanceModeEnabled() || shape !in AvatarShape.ANIMATED)) AvatarShape.CIRCLE else shape
    }

    fun setAvatarShape(shape: AvatarShape) {
        if (shape.isAnimated && isPerformanceModeEnabled()) return
        defaultPrefs.edit { putString(SETTINGS_AVATAR_SHAPE_KEY, shape.storageKey) }
    }

    /**
     * In which rooms incoming photos/videos are shown directly rather than behind a tap-to-reveal placeholder.
     * A room may override the account-wide mode; passing null asks for the account-wide one.
     */
    fun getMediaPreviewMode(roomId: String? = null): MediaPreviewMode {
        roomId?.let { getRoomMediaPreviewOverride(it) }?.let { return it }
        return MediaPreviewMode.fromValue(defaultPrefs.getString(SETTINGS_MEDIA_PREVIEW_KEY, MediaPreviewMode.ALWAYS_SHOW.value))
    }

    fun setMediaPreviewMode(mode: MediaPreviewMode) {
        defaultPrefs.edit { putString(SETTINGS_MEDIA_PREVIEW_KEY, mode.value) }
    }

    // Defaults must match DefaultLightweightSettingsStorage, which is what the send path reads.
    fun getLinkPreviewSource(userId: String, isEncrypted: Boolean): LinkPreviewSource {
        return LinkPreviewSource.fromValue(defaultPrefs.getString(accountLinkPreviewKey(userId, isEncrypted), null))
                ?: if (isEncrypted) LinkPreviewSource.DEVICE else LinkPreviewSource.SERVER
    }

    fun setLinkPreviewSource(userId: String, isEncrypted: Boolean, source: LinkPreviewSource) {
        defaultPrefs.edit { putString(accountLinkPreviewKey(userId, isEncrypted), source.value) }
    }

    private fun accountLinkPreviewKey(userId: String, isEncrypted: Boolean) =
            "${if (isEncrypted) SETTINGS_LINK_PREVIEW_ENCRYPTED_KEY else SETTINGS_LINK_PREVIEW_UNENCRYPTED_KEY}_$userId"

    /** null means the room follows the account-wide setting for its kind of room. */
    fun getRoomLinkPreviewOverride(userId: String, roomId: String): LinkPreviewSource? {
        return LinkPreviewSource.fromValue(defaultPrefs.getString(roomLinkPreviewKey(userId, roomId), null))
    }

    fun setRoomLinkPreviewOverride(userId: String, roomId: String, source: LinkPreviewSource?) {
        val key = roomLinkPreviewKey(userId, roomId)
        defaultPrefs.edit {
            if (source == null) remove(key) else putString(key, source.value)
        }
    }

    private fun roomLinkPreviewKey(userId: String, roomId: String) = "${SETTINGS_LINK_PREVIEW_SOURCE_KEY}_${userId}_$roomId"

    fun setHideInviteAvatars(hide: Boolean) {
        defaultPrefs.edit { putBoolean(SETTINGS_HIDE_INVITE_AVATARS_KEY, hide) }
    }

    /** Whether this device has reconciled its media-preview settings with MSC4278 account data at least once. */
    fun hasSyncedMediaPreviewConfig(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_MEDIA_PREVIEW_SYNCED_KEY, false)
    }

    fun setMediaPreviewConfigSynced() {
        defaultPrefs.edit { putBoolean(SETTINGS_MEDIA_PREVIEW_SYNCED_KEY, true) }
    }

    /** null means the room inherits the account-wide mode. */
    fun getRoomMediaPreviewOverride(roomId: String): MediaPreviewMode? {
        return defaultPrefs.getString(roomMediaPreviewKey(roomId), null)?.let { MediaPreviewMode.fromValue(it) }
    }

    fun setRoomMediaPreviewOverride(roomId: String, mode: MediaPreviewMode?) {
        defaultPrefs.edit {
            if (mode == null) remove(roomMediaPreviewKey(roomId)) else putString(roomMediaPreviewKey(roomId), mode.value)
        }
    }

    private fun roomMediaPreviewKey(roomId: String) = "${SETTINGS_MEDIA_PREVIEW_KEY}_$roomId"

    /**
     * Whether hidden media shows a flat solid colour instead of its blurhash (revealed on tap).
     */
    fun useSolidColorForHiddenMedia(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_MEDIA_PREVIEW_SOLID_KEY, false)
    }

    /**
     * Whether, in rooms where media is hidden, avatars are also forced to the default placeholder
     * (timeline, member list and the member profile opened from that room). Only meaningful when the
     * media-preview mode isn't [MediaPreviewMode.ALWAYS_SHOW].
     */
    fun hideAvatarsInHiddenMediaRooms(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_HIDE_AVATARS_KEY, false)
    }

    /**
     * Whether incoming room/DM invites in the room and space lists show the default placeholder avatar
     * instead of the inviter-controlled one — a safety toggle against unsolicited invite avatars.
     */
    fun hideInviteAvatars(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_HIDE_INVITE_AVATARS_KEY, false)
    }

    fun roomBadgeConfig() = RoomBadgeConfig(
            showEncryption = defaultPrefs.getBoolean(SETTINGS_ROOM_ENCRYPTION_BADGE_KEY, true),
            showPublic = defaultPrefs.getBoolean(SETTINGS_ROOM_PUBLIC_BADGE_KEY, true),
    )

    fun roomListBadgeConfig() =
            if (defaultPrefs.getBoolean(SETTINGS_ROOM_LIST_BADGES_KEY, true)) roomBadgeConfig() else RoomBadgeConfig.NONE

    fun roomBadgeChanges(): Flow<Unit> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in ROOM_BADGE_KEYS) trySend(Unit)
        }
        subscribeToChanges(listener)
        awaitClose { unsubscribeToChanges(listener) }
    }

    /**
     * Tells if the typing notifications should be sent.
     *
     * @return true to send the typing notifs
     */
    fun sendTypingNotifs(roomId: String): Boolean {
        return getRoomSendTypingNotifsOverride(roomId) ?: defaultPrefs.getBoolean(SETTINGS_SEND_TYPING_NOTIF_KEY, false)
    }

    /** Yes or no for this room whatever the account says, or null to follow it. */
    fun getRoomSendTypingNotifsOverride(roomId: String): Boolean? = getRoomBooleanOverride("${SETTINGS_SEND_TYPING_NOTIF_KEY}_$roomId")

    fun setRoomSendTypingNotifsOverride(roomId: String, send: Boolean?) {
        setRoomBooleanOverride("${SETTINGS_SEND_TYPING_NOTIF_KEY}_$roomId", send)
    }

    /**
     * Tells if outbound read receipts should be public (`m.read`, peers can see them).
     * When false (default), receipts are sent as `m.read.private` — the server still tracks
     * the read state for unread counts and cross-device sync, but other users don't see them.
     */
    fun sendReadReceipts(roomId: String): Boolean {
        return getRoomSendReadReceiptsOverride(roomId) ?: defaultPrefs.getBoolean(SETTINGS_SEND_READ_RECEIPT_KEY, false)
    }

    /** Yes or no for this room whatever the account says, or null to follow it. */
    fun getRoomSendReadReceiptsOverride(roomId: String): Boolean? = getRoomBooleanOverride("${SETTINGS_SEND_READ_RECEIPT_KEY}_$roomId")

    fun setRoomSendReadReceiptsOverride(roomId: String, send: Boolean?) {
        setRoomBooleanOverride("${SETTINGS_SEND_READ_RECEIPT_KEY}_$roomId", send)
    }

    private fun getRoomBooleanOverride(key: String): Boolean? =
            if (defaultPrefs.contains(key)) defaultPrefs.getBoolean(key, false) else null

    private fun setRoomBooleanOverride(key: String, value: Boolean?) {
        defaultPrefs.edit {
            if (value == null) remove(key) else putBoolean(key, value)
        }
    }

    /**
     * Tells of the missing notifications rooms must be displayed at left (home screen).
     *
     * @return true to move the missed notifications to the left side
     */
    fun pinMissedNotifications(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_PIN_MISSED_NOTIFICATIONS_PREFERENCE_KEY, true)
    }

    /**
     * Tells of the unread rooms must be displayed at left (home screen).
     *
     * @return true to move the unread room to the left side
     */
    fun pinUnreadMessages(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_PIN_UNREAD_MESSAGES_PREFERENCE_KEY, true)
    }

    /**
     * Tells if the phone must vibrate when mentioning.
     *
     * @return true
     */
    fun vibrateWhenMentioning(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_VIBRATE_ON_MENTION_KEY, false)
    }

    /**
     * Tells if a dialog has been displayed to ask to use the analytics tracking (piwik, matomo, etc.).
     *
     * @return true if a dialog has been displayed to ask to use the analytics tracking
     */
    fun didAskToUseAnalytics(): Boolean {
        return defaultPrefs.getBoolean(DID_ASK_TO_USE_ANALYTICS_TRACKING_KEY, false)
    }

    /**
     * To call if the user has been asked for analytics tracking.
     *
     */
    fun setDidAskToUseAnalytics() {
        defaultPrefs.edit {
            putBoolean(DID_ASK_TO_USE_ANALYTICS_TRACKING_KEY, true)
        }
    }

    /**
     * Tells if the user wants to see URL previews in the timeline.
     *
     * @return true if the user wants to see URL previews in the timeline
     */
    fun showUrlPreviews(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_URL_PREVIEW_KEY, true)
    }

    /**
     * Tells if message should be send by pressing enter on the soft keyboard.
     *
     * @return true to send message with enter
     */
    fun sendMessageWithEnter(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SEND_MESSAGE_WITH_ENTER, false)
    }

    /**
     * Tells if the emoji keyboard button should be visible or not.
     *
     * @return true to show emoji keyboard button.
     */
    fun showEmojiKeyboard(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_EMOJI_KEYBOARD, true)
    }

    /**
     * Tells if the composer should use the flat classic layout instead of the boxed modern one.
     */
    fun useClassicComposer(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_CLASSIC_COMPOSER, true)
    }

    fun useCompactRepliesAndEdits(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_COMPACT_REPLIES_EDITS, false)
    }

    /**
     * When uploaded file names are replaced with a random id (keeping the extension). The old
     * on/off setting seeds it, so a device that had it on keeps it on.
     */
    fun uploadFilenameMode(): PrivacyMode {
        defaultPrefs.getString(SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_MODE_KEY, null)?.let {
            return PrivacyMode.fromValue(it)
        }
        val legacy = tryOrNull { defaultPrefs.getBoolean(SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_KEY, false) } ?: false
        return if (legacy) PrivacyMode.ALWAYS else PrivacyMode.NEVER
    }

    /** Always or never for this room whatever the account says, or null to follow it. */
    fun getRoomRandomizeFilenamesOverride(roomId: String): Boolean? =
            defaultPrefs.getString(roomRandomizeFilenamesKey(roomId), null)?.let { it == PrivacyMode.ALWAYS.value }

    fun setRoomRandomizeFilenamesOverride(roomId: String, randomize: Boolean?) {
        defaultPrefs.edit {
            val key = roomRandomizeFilenamesKey(roomId)
            if (randomize == null) {
                remove(key)
            } else {
                putString(key, if (randomize) PrivacyMode.ALWAYS.value else PrivacyMode.NEVER.value)
            }
        }
    }

    private fun roomRandomizeFilenamesKey(roomId: String) = "${SETTINGS_RANDOMIZE_UPLOAD_FILENAMES_MODE_KEY}_$roomId"

    /**
     * When identifying metadata is taken off an upload. The SDK reads the old on/off setting for
     * its own uploads (avatars and the like), so that is kept in step with this one.
     */
    fun stripMediaMetadataMode(): PrivacyMode {
        defaultPrefs.getString(SETTINGS_STRIP_MEDIA_METADATA_MODE_KEY, null)?.let { return PrivacyMode.fromValue(it) }
        val legacy = tryOrNull { defaultPrefs.getBoolean(SETTINGS_STRIP_MEDIA_METADATA_KEY, true) } ?: true
        return if (legacy) PrivacyMode.ALWAYS else PrivacyMode.NEVER
    }

    fun setStripMediaMetadataMode(mode: PrivacyMode) {
        defaultPrefs.edit {
            putString(SETTINGS_STRIP_MEDIA_METADATA_MODE_KEY, mode.value)
            putBoolean(SETTINGS_STRIP_MEDIA_METADATA_KEY, mode == PrivacyMode.ALWAYS)
        }
    }

    /** Always or never for this room whatever the account says, or null to follow it. */
    fun getRoomStripMetadataOverride(roomId: String): Boolean? =
            defaultPrefs.getString(roomStripMetadataKey(roomId), null)?.let { it == PrivacyMode.ALWAYS.value }

    fun setRoomStripMetadataOverride(roomId: String, strip: Boolean?) {
        defaultPrefs.edit {
            val key = roomStripMetadataKey(roomId)
            if (strip == null) {
                remove(key)
            } else {
                putString(key, if (strip) PrivacyMode.ALWAYS.value else PrivacyMode.NEVER.value)
            }
        }
    }

    private fun roomStripMetadataKey(roomId: String) = "${SETTINGS_STRIP_MEDIA_METADATA_MODE_KEY}_$roomId"

    fun useMessageBubblesLayout(): Boolean {
        return BubbleThemeUtils(context).isBubbleEnabled()
    }

    /**
     * Tells if direct rooms with no explicit name/avatar should be rendered using the display name
     * and avatar of the user the room is a DM with.
     */
    fun overrideDirectChatDisplay(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_OVERRIDE_DM_DISPLAY_KEY, true)
    }

    /**
     * Tells if user should always appear offline or not.
     *
     * @return true if user should always appear offline
     */
    fun userAlwaysAppearsOffline(): Boolean {
        return defaultPrefs.getBoolean(
                SETTINGS_PRESENCE_USER_ALWAYS_APPEARS_OFFLINE,
                getDefault(im.vector.app.config.R.bool.settings_presence_user_always_appears_offline_default)
        )
    }

    /**
     * Tells if all the events must be displayed ie even the redacted events.
     *
     * @return true to display all the events even the redacted ones.
     */
    fun displayAllEvents(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_DISPLAY_ALL_EVENTS_KEY, false)
    }

    /**
     * The user does not allow screenshots of the application.
     */
    fun useFlagSecure(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SECURITY_USE_FLAG_SECURE, false)
    }

    /** Whether the keyboard should disable personalized learning. */
    fun useIncognitoKeyboard(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SECURITY_INCOGNITO_KEYBOARD_PREFERENCE_KEY, false)
    }

    fun isVpnWarnOnLaunchEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_VPN_WARN_ON_LAUNCH_KEY, false)
    }

    fun isVpnConfirmSwitchEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_VPN_CONFIRM_ACCOUNT_SWITCH_KEY, false)
    }

    fun getVpnExcludedSessionIds(): Set<String> {
        return defaultPrefs.getStringSet(SETTINGS_VPN_EXCLUDED_SESSION_IDS_KEY, emptySet()).orEmpty()
    }

    fun setVpnSessionExcluded(sessionId: String, excluded: Boolean) {
        val current = getVpnExcludedSessionIds().toMutableSet()
        if (excluded) current.add(sessionId) else current.remove(sessionId)
        defaultPrefs.edit { putStringSet(SETTINGS_VPN_EXCLUDED_SESSION_IDS_KEY, current) }
    }

    fun isVpnOffAcknowledged(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_VPN_OFF_ACKNOWLEDGED_KEY, false)
    }

    fun setVpnOffAcknowledged(acknowledged: Boolean) {
        defaultPrefs.edit { putBoolean(SETTINGS_VPN_OFF_ACKNOWLEDGED_KEY, acknowledged) }
    }

    fun wasVpnLastObservedOn(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_VPN_LAST_OBSERVED_ON_KEY, false)
    }

    fun setVpnLastObservedOn(on: Boolean) {
        defaultPrefs.edit { putBoolean(SETTINGS_VPN_LAST_OBSERVED_ON_KEY, on) }
    }

    /** Whether decrypted messages are indexed locally so encrypted rooms are searchable. */
    fun searchEncryptedRoomsEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SEARCH_ENCRYPTED_ROOMS_PREFERENCE_KEY, true)
    }

    /** Whether unencrypted rooms should use the server-side search instead of the local index. */
    fun searchUnencryptedRoomsOnServer(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SEARCH_UNENCRYPTED_ON_SERVER_PREFERENCE_KEY, false)
    }

    /**
     * The user enable protecting app access with pin code.
     * Currently we use the pin code store to know if the pin is enabled, so this is not used
     */
    fun useFlagPinCode(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SECURITY_USE_PIN_CODE_FLAG, false)
    }

    fun setUseBiometricToUnlock(value: Boolean) {
        defaultPrefs.edit { putBoolean(SETTINGS_SECURITY_USE_BIOMETRICS_FLAG, value) }
    }

    fun useBiometricsToUnlock(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SECURITY_USE_BIOMETRICS_FLAG, true)
    }

    fun useGracePeriod(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SECURITY_USE_GRACE_PERIOD_FLAG, true)
    }

    fun directShareEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_DIRECT_SHARE, true)
    }

    fun appShortcutsEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_APP_SHORTCUTS, true)
    }

    fun isEmojiAutocompleteEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_ENABLE_EMOJI_AUTOCOMPLETE, true)
    }

    fun isVoiceMessageButtonEnabled(): Boolean {
        // Voice-message recording (waveform + MediaCodec/libopus) is gated to KitKat+ on this fork; below
        // that the composer never shows the recorder, so its classes aren't loaded on ICS.
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT &&
                defaultPrefs.getBoolean(SETTINGS_ENABLE_VOICE_MESSAGE_BUTTON, true)
    }

    fun isPerfLoggingEnabled(): Boolean {
        // Gated on developer mode so toggling dev mode off also stops perf logging,
        // mirroring the XML dependency.
        return developerMode() && defaultPrefs.getBoolean(SETTINGS_PERF_LOGGING_ENABLED, false)
    }

    /**
     * Return true if Pin code is disabled, or if user set the settings to see full notification content.
     */
    fun useCompleteNotificationFormat(): Boolean {
        return !useFlagPinCode() ||
                defaultPrefs.getBoolean(SETTINGS_SECURITY_USE_COMPLETE_NOTIFICATIONS_FLAG, true)
    }

    fun backgroundSyncTimeOut(): Int {
        return tryOrNull {
            // The xml pref is saved as a string so use getString and parse
            defaultPrefs.getString(SETTINGS_SET_SYNC_TIMEOUT_PREFERENCE_KEY, null)?.toInt()
        } ?: BackgroundSyncMode.DEFAULT_SYNC_TIMEOUT_SECONDS
    }

    fun setBackgroundSyncTimeout(timeInSecond: Int) {
        defaultPrefs
                .edit()
                .putString(SETTINGS_SET_SYNC_TIMEOUT_PREFERENCE_KEY, timeInSecond.toString())
                .apply()
    }

    fun backgroundSyncDelay(): Int {
        return tryOrNull {
            // The xml pref is saved as a string so use getString and parse
            defaultPrefs.getString(SETTINGS_SET_SYNC_DELAY_PREFERENCE_KEY, null)?.toInt()
        } ?: BackgroundSyncMode.DEFAULT_SYNC_DELAY_SECONDS
    }

    fun setBackgroundSyncDelay(timeInSecond: Int) {
        defaultPrefs
                .edit()
                .putString(SETTINGS_SET_SYNC_DELAY_PREFERENCE_KEY, timeInSecond.toString())
                .apply()
    }

    fun isBackgroundSyncEnabled(): Boolean {
        return getFdroidSyncBackgroundMode() != BackgroundSyncMode.FDROID_BACKGROUND_SYNC_MODE_DISABLED
    }

    fun setFdroidSyncBackgroundMode(mode: BackgroundSyncMode) {
        defaultPrefs
                .edit()
                .putString(SETTINGS_FDROID_BACKGROUND_SYNC_MODE, mode.name)
                .apply()
    }

    fun getFdroidSyncBackgroundMode(): BackgroundSyncMode {
        return try {
            val strPref = defaultPrefs
                    .getString(SETTINGS_FDROID_BACKGROUND_SYNC_MODE, BackgroundSyncMode.FDROID_BACKGROUND_SYNC_MODE_FOR_BATTERY.name)
            BackgroundSyncMode.values().firstOrNull { it.name == strPref } ?: BackgroundSyncMode.FDROID_BACKGROUND_SYNC_MODE_FOR_BATTERY
        } catch (e: Throwable) {
            BackgroundSyncMode.FDROID_BACKGROUND_SYNC_MODE_FOR_BATTERY
        }
    }

    /** The push gateway the user pinned, or null to accept whatever the distributor advertises. */
    fun customPushGateway(): String? {
        return defaultPrefs.getString(SETTINGS_PUSH_GATEWAY_KEY, null)?.takeIf { it.isNotBlank() }
    }

    fun setCustomPushGateway(gateway: String?) {
        defaultPrefs.edit {
            putString(SETTINGS_PUSH_GATEWAY_KEY, gateway?.takeIf { it.isNotBlank() })
        }
    }

    fun prefSpacesShowAllRoomInHome(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_PREF_SPACE_SHOW_ALL_ROOM_IN_HOME, true)
    }

    /*
     * Photo / video picker
     */
    fun getTakePhotoVideoMode(): Int {
        return defaultPrefs.getInt(TAKE_PHOTO_VIDEO_MODE, TAKE_PHOTO_VIDEO_MODE_ALWAYS_ASK)
    }

    fun setTakePhotoVideoMode(mode: Int) {
        return defaultPrefs.edit {
            putInt(TAKE_PHOTO_VIDEO_MODE, mode)
        }
    }

    fun labsEnableLiveLocation(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_LIVE_LOCATION, false)
    }

    fun setLiveLocationLabsEnabled(isEnabled: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_LABS_ENABLE_LIVE_LOCATION, isEnabled)
        }
    }

    /**
     * Indicates whether or not thread messages are enabled.
     */
    fun areThreadMessagesEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_THREAD_MESSAGES, getDefault(im.vector.app.config.R.bool.settings_labs_thread_messages_default))
    }

    /**
     * Manually sets thread messages enabled, useful for migrating users from io.element.thread.
     */
    fun setThreadMessagesEnabled() {
        defaultPrefs
                .edit()
                .putBoolean(SETTINGS_LABS_ENABLE_THREAD_MESSAGES, true)
                .apply()
    }

    /**
     * Indicates whether or not user changed threads flag manually. We need this to not force flag to be enabled on app start.
     * Should be removed when Threads flag will be removed
     */
    fun wasThreadFlagChangedManually(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_THREAD_MESSAGES_CHANGED_BY_USER, false)
    }

    /**
     * Sets the flag to indicate that user changed threads flag (e.g. disabled them).
     */
    fun setThreadFlagChangedManually() {
        defaultPrefs
                .edit()
                .putBoolean(SETTINGS_LABS_THREAD_MESSAGES_CHANGED_BY_USER, true)
                .apply()
    }

    /**
     * Indicates whether or not the user will be notified about the new thread support.
     * We should notify the user only if he had old thread support enabled.
     */
    fun shouldNotifyUserAboutThreads(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_THREAD_MESSAGES_OLD_CLIENTS, false)
    }

    /**
     * Indicates that the user have been notified about threads migration.
     */
    fun userNotifiedAboutThreads() {
        defaultPrefs
                .edit()
                .putBoolean(SETTINGS_LABS_ENABLE_THREAD_MESSAGES_OLD_CLIENTS, false)
                .apply()
    }

    /**
     * Indicates whether or not we should clear cache for threads migration.
     * Default value is true, for fresh installs and updates
     */
    fun shouldMigrateThreads(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_THREAD_MESSAGES_SYNCED, true)
    }

    /**
     * Indicates that there no longer threads migration needed.
     */
    fun setShouldMigrateThreads(shouldMigrate: Boolean) {
        defaultPrefs
                .edit()
                .putBoolean(SETTINGS_THREAD_MESSAGES_SYNCED, shouldMigrate)
                .apply()
    }

    /**
     * Sets the space backstack that is used for up navigation.
     * This needs to be persisted because navigating up through spaces should work across sessions.
     *
     * Only the IDs of the spaces are stored.
     */
    fun setSpaceBackstack(spaceBackstack: List<String?>, sessionId: String?) {
        val spaceIdsJoined = spaceBackstack.takeIf { it.isNotEmpty() }?.joinToString(",")
        defaultPrefs.edit().putString(spaceBackstackKey(sessionId), spaceIdsJoined).apply()
    }

    /**
     * Gets the space backstack used for up navigation.
     */
    fun getSpaceBackstack(sessionId: String?): List<String?> {
        val spaceIdsJoined = defaultPrefs.getString(spaceBackstackKey(sessionId), null)
        return spaceIdsJoined?.takeIf { it.isNotEmpty() }?.split(",").orEmpty()
    }

    // Per-account: popping another account's space ids after a switch navigates into spaces
    // the current account may not even be in.
    private fun spaceBackstackKey(sessionId: String?) =
            if (sessionId == null) SETTINGS_PERSISTED_SPACE_BACKSTACK else "${SETTINGS_PERSISTED_SPACE_BACKSTACK}_$sessionId"

    /**
     * Indicates whether or not new app layout is enabled.
     */
    fun isNewAppLayoutEnabled(): Boolean {
        return vectorFeatures.isNewAppLayoutFeatureEnabled() &&
                defaultPrefs.getBoolean(SETTINGS_LABS_NEW_APP_LAYOUT_KEY, getDefault(im.vector.app.config.R.bool.settings_labs_new_app_layout_default))
    }

    fun scrollAnimationStyle(): String {
        return defaultPrefs.getString(SETTINGS_SCROLL_ANIMATION_KEY, "none") ?: "none"
    }

    fun arePerMessageProfilesEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_ENABLE_PER_MESSAGE_PROFILES, true)
    }

    fun combinedOverview(): Boolean {
        return !isNewAppLayoutEnabled() && defaultPrefs.getBoolean(SETTINGS_SINGLE_OVERVIEW, false)
    }

    fun jumpToBottomOnSend(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_JUMP_TO_BOTTOM_ON_SEND, false)
    }

    fun jumpBackToReplySource(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_JUMP_BACK_TO_REPLY_SOURCE, true)
    }

    fun jumpBackThroughReplyChain(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_JUMP_BACK_REPLY_CHAIN, false)
    }

    fun isRoomSectionCollapsed(sectionName: String): Boolean {
        return defaultPrefs.getStringSet(SETTINGS_COLLAPSED_ROOM_SECTIONS, emptySet()).orEmpty().contains(sectionName)
    }

    fun setRoomSectionCollapsed(sectionName: String, collapsed: Boolean) {
        val current = defaultPrefs.getStringSet(SETTINGS_COLLAPSED_ROOM_SECTIONS, emptySet()).orEmpty().toMutableSet()
        if (collapsed) current.add(sectionName) else current.remove(sectionName)
        defaultPrefs.edit { putStringSet(SETTINGS_COLLAPSED_ROOM_SECTIONS, current) }
    }

    /**
     * Indicates whether or not deferred DMs are enabled.
     */
    fun isDeferredDmEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LABS_DEFERRED_DM_KEY, getDefault(im.vector.app.config.R.bool.settings_labs_deferred_dm_default))
    }

    fun showLiveSenderInfo(): Boolean {
        return defaultPrefs.getBoolean(
                SETTINGS_TIMELINE_SHOW_LIVE_SENDER_INFO,
                getDefault(im.vector.app.config.R.bool.settings_timeline_show_live_sender_info_default)
        )
    }

    fun isLineWrappingEnabled(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_TIMELINE_LINE_WRAP_KEY, true)
    }

    fun codeBlockPalette(): CodePalette = CodePalette.of(defaultPrefs.getString(SETTINGS_CODE_PALETTE_KEY, null))

    fun setCodeBlockPalette(palette: CodePalette) {
        defaultPrefs.edit { putString(SETTINGS_CODE_PALETTE_KEY, palette.name) }
    }

    fun showPinnedMessagesBanner(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_PINNED_MESSAGES_BANNER_KEY, true)
    }

    fun showFloatingDateHeader(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SHOW_FLOATING_DATE_HEADER_KEY, true)
    }

    /**
     * Local mirror of the account-wide quick reactions (see QuickReactionsDataSource), stored whitespace-separated.
     * A missing key means the built-in defaults, an explicitly-set empty value means the user removed them all
     * (so the row is hidden) — that's why empty and unset are kept distinct.
     */
    fun getQuickReactions(): List<String> {
        val raw = defaultPrefs.getString(SETTINGS_QUICK_REACTIONS_KEY, null)
                ?: return EmojiDataSource.quickEmojis
        if (raw.startsWith("[")) {
            tryOrNull { JSONArray(raw) }?.let { array ->
                return (0 until array.length()).mapNotNull { array.optString(it).takeIf { entry -> entry.isNotBlank() } }
            }
        }
        // Older builds stored a space-joined string.
        return raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    fun hasQuickReactionsOverride(): Boolean {
        return defaultPrefs.contains(SETTINGS_QUICK_REACTIONS_KEY)
    }

    /** Whether the mirror has ever been reconciled with the account, i.e. whether an unset key can be trusted. */
    fun hasSyncedQuickReactions(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_QUICK_REACTIONS_SYNCED_KEY, false)
    }

    fun setQuickReactionsSynced() {
        defaultPrefs.edit {
            putBoolean(SETTINGS_QUICK_REACTIONS_SYNCED_KEY, true)
        }
    }

    fun setQuickReactions(reactions: List<String>) {
        defaultPrefs.edit {
            putString(SETTINGS_QUICK_REACTIONS_KEY, JSONArray(reactions).toString())
        }
    }

    /** Forget the user's customisation so [getQuickReactions] returns the built-in defaults again. */
    fun resetQuickReactions() {
        defaultPrefs.edit {
            remove(SETTINGS_QUICK_REACTIONS_KEY)
        }
    }

    fun getCustomGradients(): List<CustomGradient> {
        val raw = defaultPrefs.getString(SETTINGS_CUSTOM_GRADIENTS_KEY, null) ?: return emptyList()
        val array = tryOrNull { JSONArray(raw) } ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            tryOrNull {
                val entry = array.getJSONObject(index)
                val colors = entry.getJSONArray("colors")
                CustomGradient(entry.getString("label"), (0 until colors.length()).map { colors.getInt(it) })
            }?.takeIf { it.isValid() }
        }.distinctBy { CustomGradient.labelKey(it.label) }
    }

    fun setCustomGradients(gradients: List<CustomGradient>) {
        require(gradients.all { it.isValid() })
        require(gradients.map { CustomGradient.labelKey(it.label) }.distinct().size == gradients.size)
        val array = JSONArray()
        gradients.forEach { gradient ->
            array.put(JSONObject().put("label", gradient.label).put("colors", JSONArray(gradient.colors)))
        }
        defaultPrefs.edit { putString(SETTINGS_CUSTOM_GRADIENTS_KEY, array.toString()) }
    }

    fun loadRoomAtFirstUnread(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_OPEN_CHATS_AT_FIRST_UNREAD, false)
    }

    override fun includeSpaceMembersAsSpaceRooms(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_SPACE_MEMBERS_IN_SPACE_ROOMS, true)
    }

    override fun linkifyMscReferencesOnSend(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_LINKIFY_MSC_REFERENCES_KEY, true)
    }

    override fun mscLinkBaseUrl(): String {
        return when (defaultPrefs.getString(SETTINGS_MSC_LINK_SERVICE_KEY, null)) {
            "sable" -> VectorAutoLinkPatterns.MSC_SABLE_BASE_URL
            else -> MatrixPatterns.MSC_GITHUB_BASE_URL
        }
    }

    override fun preventUnintendedMarkdown(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_PREVENT_UNINTENDED_MARKDOWN_KEY, true)
    }

    fun compactQuickReactions(): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_COMPACT_QUICK_REACTIONS_KEY, true)
    }

    fun showIpAddressInSessionManagerScreens(): Boolean {
        return defaultPrefs.getBoolean(
                SETTINGS_SESSION_MANAGER_SHOW_IP_ADDRESS,
                getDefault(im.vector.app.config.R.bool.settings_session_manager_show_ip_address)
        )
    }

    fun setIpAddressVisibilityInDeviceManagerScreens(isVisible: Boolean) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_SESSION_MANAGER_SHOW_IP_ADDRESS, isVisible)
        }
    }

    fun getUnverifiedSessionsAlertLastShownMillis(deviceId: String): Long {
        return defaultPrefs.getLong(SETTINGS_UNVERIFIED_SESSIONS_ALERT_LAST_SHOWN_MILLIS + deviceId, 0)
    }

    fun setUnverifiedSessionsAlertLastShownMillis(deviceId: String, lastShownMillis: Long) {
        defaultPrefs.edit {
            putLong(SETTINGS_UNVERIFIED_SESSIONS_ALERT_LAST_SHOWN_MILLIS + deviceId, lastShownMillis)
        }
    }

    fun isNewLoginAlertShownForDevice(deviceId: String): Boolean {
        return defaultPrefs.getBoolean(SETTINGS_NEW_LOGIN_ALERT_SHOWN_FOR_DEVICE + deviceId, false)
    }

    fun setNewLoginAlertShownForDevice(deviceId: String) {
        defaultPrefs.edit {
            putBoolean(SETTINGS_NEW_LOGIN_ALERT_SHOWN_FOR_DEVICE + deviceId, true)
        }
    }

    fun hadExistingLegacyData(): Boolean {
        return defaultPrefs.getBoolean(HAD_EXISTING_LEGACY_DATA, false)
    }

    fun setHadExistingLegacyData(had: Boolean) {
        defaultPrefs.edit {
            putBoolean(HAD_EXISTING_LEGACY_DATA, had)
        }
    }

    fun isOnRustCrypto(): Boolean {
        return defaultPrefs.getBoolean(IS_ON_RUST_CRYPTO, false)
    }

    fun setIsOnRustCrypto(boolean: Boolean) {
        defaultPrefs.edit {
            putBoolean(IS_ON_RUST_CRYPTO, boolean)
        }
    }
}
