/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.imagepack.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class ImagePackPickerViewModel @Inject constructor(
        private val repository: ImagePackRepository,
) : ViewModel() {

    data class State(val data: ImagePackListController.Data? = null, val loading: Boolean = true)

    val state = MutableStateFlow(State())
    var query = ""
    private var started = false

    fun start(sourceRoomId: String?) {
        if (started) return
        started = true
        viewModelScope.launch {
            var firstEmission = true
            try {
                repository.editableStickerPacksLive(sourceRoomId).collect { data ->
                    state.value = State(data, loading = firstEmission)
                    firstEmission = false
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Timber.e(failure, "Add sticker: pack list failed")
                state.value = State(
                        data = state.value.data ?: ImagePackListController.Data(
                                packs = emptyList(),
                                canCreateRoomPack = false,
                                inRoom = false,
                                emptyTextRes = CommonStrings.unknown_error,
                        ),
                        loading = false,
                )
            }
        }
    }
}
