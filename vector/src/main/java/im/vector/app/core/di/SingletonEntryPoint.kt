/*
 * Copyright 2021-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.core.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import im.vector.app.EmojiSpanify
import im.vector.app.core.dialogs.UnrecognizedCertificateDialog
import im.vector.app.core.error.ErrorFormatter
import im.vector.app.core.vpn.VpnGateState
import im.vector.app.features.home.AvatarRenderer
import im.vector.app.features.media.ImageContentRenderer
import im.vector.app.features.navigation.Navigator
import im.vector.app.features.permalink.PermalinkHandler
import im.vector.app.features.pin.PinLocker
import im.vector.app.features.session.SessionListener
import im.vector.app.features.settings.VectorPreferences
import im.vector.app.features.ui.UiStateRepository
import im.vector.lib.core.utils.timer.Clock
import kotlinx.coroutines.CoroutineScope
import org.matrix.android.sdk.api.auth.AuthenticationService

@InstallIn(SingletonComponent::class)
@EntryPoint
interface SingletonEntryPoint {

    fun sessionListener(): SessionListener

    fun avatarRenderer(): AvatarRenderer

    fun imageContentRenderer(): ImageContentRenderer

    fun activeSessionHolder(): ActiveSessionHolder

    fun authenticationService(): AuthenticationService

    fun emojiSpanify(): EmojiSpanify

    fun unrecognizedCertificateDialog(): UnrecognizedCertificateDialog

    fun navigator(): Navigator

    fun permalinkHandler(): PermalinkHandler

    fun clock(): Clock

    fun errorFormatter(): ErrorFormatter

    fun vectorPreferences(): VectorPreferences

    fun uiStateRepository(): UiStateRepository

    fun pinLocker(): PinLocker

    fun vpnGateState(): VpnGateState

    fun appCoroutineScope(): CoroutineScope
}
