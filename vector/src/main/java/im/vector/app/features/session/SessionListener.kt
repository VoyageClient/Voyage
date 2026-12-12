/*
 * Copyright 2019-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.session

import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import im.vector.app.core.extensions.postLiveEvent
import im.vector.app.core.utils.LiveEvent
import kotlinx.coroutines.cancelChildren
import org.matrix.android.sdk.api.failure.GlobalError
import org.matrix.android.sdk.api.network.ssl.Fingerprint
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.statistics.StatisticEvent
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionListener @Inject constructor(
        private val shadowBanState: ShadowBanState,
) : Session.Listener {

    private val _globalErrorLiveData = MutableLiveData<LiveEvent<GlobalError>>()
    val globalErrorLiveData: LiveData<LiveEvent<GlobalError>>
        get() = _globalErrorLiveData

    private val _syncCertificateError = MutableLiveData<LiveEvent<SyncCertificateError>>()
    val syncCertificateError: LiveData<LiveEvent<SyncCertificateError>> get() = _syncCertificateError
    private val syncCertificateRetryAfter = mutableMapOf<Pair<String, Fingerprint>, Long>()

    @MainThread
    fun refuseSyncCertificate(session: Session, fingerprint: Fingerprint) {
        syncCertificateRetryAfter[session.sessionId to fingerprint] = Long.MAX_VALUE
        dismissSyncCertificateError(session, fingerprint)
    }

    @MainThread
    fun onAppForegrounded() {
        val now = SystemClock.elapsedRealtime()
        // A failure reported before the relaunch may no longer apply.
        syncCertificateRetryAfter.entries.forEach { it.setValue(now) }
    }

    @MainThread
    fun pendingSyncCertificateError(session: Session): GlobalError.CertificateError? {
        val pending = _syncCertificateError.value ?: return null
        val (sourceSession, error, occurredAt) = pending.peekContent()
        if (pending.hasBeenHandled || sourceSession.get() !== session) return null
        val key = session.sessionId to error.fingerprint
        val retryAfter = syncCertificateRetryAfter[key]
        if (retryAfter != null && occurredAt < retryAfter) {
            pending.getContentIfNotHandled()
            return null
        }
        syncCertificateRetryAfter.remove(key)
        return error
    }

    @MainThread
    fun dismissSyncCertificateError(session: Session, fingerprint: Fingerprint) {
        val pending = _syncCertificateError.value ?: return
        val (sourceSession, error) = pending.peekContent()
        if (sourceSession.get() === session && error.fingerprint == fingerprint) {
            pending.getContentIfNotHandled()
        }
    }

    override fun onGlobalError(session: Session, globalError: GlobalError) {
        if (globalError is GlobalError.CertificateError) {
            _syncCertificateError.postLiveEvent(SyncCertificateError(WeakReference(session), globalError, SystemClock.elapsedRealtime()))
        } else {
            _globalErrorLiveData.postLiveEvent(globalError)
        }
    }

    override fun onShadowBanSuspicionChanged(session: Session, suspected: Boolean) {
        shadowBanState.setSuspected(session.myUserId, suspected)
    }

    override fun onStatisticsEvent(session: Session, statisticEvent: StatisticEvent) {
    }

    override fun onSessionStopped(session: Session) {
        session.coroutineScope.coroutineContext.cancelChildren()
    }

    override fun onClearCache(session: Session) {
        session.coroutineScope.coroutineContext.cancelChildren()
    }

    data class SyncCertificateError(val sourceSession: WeakReference<Session>, val error: GlobalError.CertificateError, val occurredAt: Long)
}
