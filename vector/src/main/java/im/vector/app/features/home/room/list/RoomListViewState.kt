/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.list

import com.airbnb.mvrx.MavericksState
import im.vector.app.features.home.RoomListDisplayMode
import org.matrix.android.sdk.api.session.room.members.ChangeMembershipState

data class RoomListViewState(
        val displayMode: RoomListDisplayMode,
        val multiSelect: Boolean = false,
        val roomMembershipChanges: Map<String, ChangeMembershipState> = emptyMap(),
        val isInitialSyncInProgress: Boolean = false,
) : MavericksState {

    constructor(args: RoomListParams) : this(displayMode = args.displayMode, multiSelect = args.multiSelect)
}
