/*
 * Copyright 2020-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial
 * Please see LICENSE files in the repository root for full details.
 */
package im.vector.app.core.dialogs

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import im.vector.app.R
import im.vector.app.core.extensions.setTextOrHide
import im.vector.app.core.resources.StringProvider
import im.vector.app.databinding.DialogSslFingerprintBinding
import im.vector.lib.strings.CommonStrings
import org.matrix.android.sdk.api.failure.Failure
import org.matrix.android.sdk.api.failure.GlobalError
import org.matrix.android.sdk.api.network.ssl.Fingerprint
import org.matrix.android.sdk.api.session.Session
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UnrecognizedCertificateDialog @Inject constructor(
        private val stringProvider: StringProvider,
) {
    private val openDialogs = mutableSetOf<Pair<String, Fingerprint>>()

    fun showForSync(
            activity: Activity,
            session: Session,
            error: GlobalError.CertificateError,
            onRefuse: () -> Unit,
            onAccept: () -> Unit,
    ): AlertDialog? {
        return show(
                activity = activity,
                key = session.sessionId to error.fingerprint,
                endpoint = stringProvider.getString(CommonStrings.generic_label_and_value, stringProvider.getString(CommonStrings.username), session.myUserId),
                verificationError = error.verificationError,
                onAccept = onAccept,
                onRefuse = onRefuse,
        )
    }

    fun show(activity: Activity, failure: Failure.UnrecognizedCertificateFailure, onAccept: () -> Unit) {
        show(
                activity = activity,
                key = failure.url to failure.fingerprint,
                endpoint = stringProvider.getString(CommonStrings.generic_label_and_value, stringProvider.getString(CommonStrings.hs_url), failure.url),
                verificationError = failure.verificationError,
                onAccept = onAccept,
        )
    }

    private fun show(
            activity: Activity,
            key: Pair<String, Fingerprint>,
            endpoint: String,
            verificationError: String?,
            onAccept: () -> Unit,
            onRefuse: (() -> Unit)? = null,
    ): AlertDialog? {
        if (key in openDialogs) return null

        val fingerprint = key.second
        val layout = activity.layoutInflater.inflate(R.layout.dialog_ssl_fingerprint, null)
        val views = DialogSslFingerprintBinding.bind(layout)
        views.sslUserId.text = endpoint
        views.sslVerificationError.setTextOrHide(verificationError?.let {
            stringProvider.getString(CommonStrings.generic_label_and_value, stringProvider.getString(CommonStrings.dialog_title_error), it)
        })
        views.sslFingerprintTitle.text = stringProvider.getString(CommonStrings.ssl_fingerprint_hash, fingerprint.hashType.toString())
        views.sslFingerprint.text = fingerprint.displayableHexRepr

        return MaterialAlertDialogBuilder(activity)
                .setView(layout)
                .setTitle(CommonStrings.ssl_could_not_verify)
                .setPositiveButton(CommonStrings.ssl_trust) { _, _ -> onAccept() }
                .setNegativeButton(if (onRefuse != null) CommonStrings.ssl_do_not_trust else CommonStrings.action_cancel) { _, _ -> onRefuse?.invoke() }
                .setOnCancelListener { onRefuse?.invoke() }
                .setOnDismissListener { openDialogs.remove(key) }
                .show()
                .also { openDialogs.add(key) }
    }
}
