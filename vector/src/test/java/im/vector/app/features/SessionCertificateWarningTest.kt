/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features

import android.app.Activity
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import im.vector.app.R
import im.vector.app.core.dialogs.UnrecognizedCertificateDialog
import im.vector.app.core.resources.StringProvider
import im.vector.app.features.session.SessionListener
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.android.sdk.api.failure.GlobalError
import org.matrix.android.sdk.api.network.ssl.Fingerprint
import org.matrix.android.sdk.api.session.Session
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionCertificateWarningTest {
    @get:Rule
    val executorRule = InstantTaskExecutorRule()

    private val listener = SessionListener(mockk())
    private val session = mockk<Session> {
        every { sessionId } returns "account-a"
        every { myUserId } returns "@alice:example.org"
    }
    private val otherSession = mockk<Session> { every { sessionId } returns "account-b" }
    private val fingerprint = Fingerprint(ByteArray(32), Fingerprint.HashType.SHA256)
    private val error = GlobalError.CertificateError(fingerprint, "Trust anchor for certification path not found")

    @Test
    fun `refusal expires only for a fresh failure after reopening the app`() {
        listener.onGlobalError(session, error)
        assertEquals(error, listener.pendingSyncCertificateError(session))

        listener.refuseSyncCertificate(session, fingerprint)
        listener.onGlobalError(session, error)
        assertNull(listener.pendingSyncCertificateError(session))

        listener.onGlobalError(session, error)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        listener.onAppForegrounded()
        assertNull(listener.pendingSyncCertificateError(session))

        listener.onGlobalError(session, error)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        listener.onAppForegrounded()
        assertNull(listener.pendingSyncCertificateError(session))

        listener.onGlobalError(session, error)
        assertEquals(error, listener.pendingSyncCertificateError(session))
    }

    @Test
    fun `refusing a certificate only suppresses the affected account`() {
        listener.refuseSyncCertificate(session, fingerprint)
        listener.onGlobalError(otherSession, error)

        assertNull(listener.pendingSyncCertificateError(session))
        assertEquals(error, listener.pendingSyncCertificateError(otherSession))
    }

    @Test
    fun `warning can be shown again until the user makes a decision`() {
        listener.onGlobalError(session, error)
        assertEquals(error, listener.pendingSyncCertificateError(session))
        assertEquals(error, listener.pendingSyncCertificateError(session))

        listener.dismissSyncCertificateError(session, fingerprint)

        assertNull(listener.pendingSyncCertificateError(session))
    }

    @Test
    fun `reloaded account does not show a pending warning from the old session`() {
        val restoredSession = mockk<Session> { every { sessionId } returns "account-a" }
        listener.onGlobalError(session, error)
        assertNull(listener.pendingSyncCertificateError(restoredSession))

        listener.onGlobalError(restoredSession, error)
        assertEquals(error, listener.pendingSyncCertificateError(restoredSession))
    }

    @Test
    fun `sync certificate warning displays the verification reason`() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            controller.get().setTheme(im.vector.lib.ui.styles.R.style.Theme_Vector_Light)
            val activity = controller.setup().get()
            val dialog = checkNotNull(
                    UnrecognizedCertificateDialog(StringProvider(activity.resources)).showForSync(activity, session, error, {}, {})
            )

            assertTrue(dialog.findViewById<TextView>(R.id.ssl_verification_error)!!.text.contains(error.verificationError!!))

            dialog.dismiss()
        }
    }
}
