/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.auth

import com.squareup.moshi.Moshi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.matrix.android.sdk.api.auth.data.HomeServerConnectionConfig
import org.matrix.android.sdk.api.failure.Failure
import org.matrix.android.sdk.api.network.ssl.Fingerprint
import org.matrix.android.sdk.internal.network.RetrofitFactory
import org.matrix.android.sdk.internal.network.ssl.PinnedTrustManager
import org.matrix.android.sdk.internal.network.ssl.UnrecognizedCertificateException
import org.matrix.android.sdk.internal.wellknown.DefaultGetWellknownTask
import org.matrix.android.sdk.internal.wellknown.GetWellknownTask
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.X509TrustManager

class WellKnownDiscoveryTest {
    @Test
    fun `advertised homeserver certificate failure reaches login with the homeserver URL`() = runTest {
        val homeServerUrl = "https://matrix.example.org"
        val reason = "Trust anchor for certification path not found"
        val certificate = mockk<X509Certificate>(relaxed = true) {
            every { encoded } returns byteArrayOf(1, 2, 3)
        }
        val fingerprint = Fingerprint.newSha256Fingerprint(certificate)
        val platformTrust = mockk<X509TrustManager> {
            every { checkServerTrusted(any(), "RSA") } throws CertificateException(reason)
        }
        val previousPin = Fingerprint(ByteArray(32), Fingerprint.HashType.SHA256)
        val trustManager = PinnedTrustManager(listOf(previousPin), platformTrust)
        val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    when (request.url().toString()) {
                        "https://example.org/.well-known/matrix/client" -> Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(ResponseBody.create(MediaType.get("application/json"), """{"m.homeserver":{"base_url":"$homeServerUrl"}}"""))
                                .build()
                        "$homeServerUrl/_matrix/client/versions" -> {
                            try {
                                trustManager.checkServerTrusted(arrayOf(certificate), "RSA")
                            } catch (failure: UnrecognizedCertificateException) {
                                throw SSLHandshakeException("Certificate rejected").apply { initCause(failure) }
                            }
                            error("Unrecognized certificate was accepted")
                        }
                        else -> error("Unexpected request URL")
                    }
                }
                .build()
        val task = DefaultGetWellknownTask({ client }, RetrofitFactory(Moshi.Builder().build()))
        val params = GetWellknownTask.Params("example.org", HomeServerConnectionConfig("https://example.org"))

        val failure = runCatching { task.execute(params) }.exceptionOrNull()

        assertEquals(Failure.UnrecognizedCertificateFailure(homeServerUrl, fingerprint, reason), failure)
    }
}
