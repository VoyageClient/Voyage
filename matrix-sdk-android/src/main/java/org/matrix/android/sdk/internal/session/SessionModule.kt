/*
 * Copyright 2020 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.session

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.OkHttpClient
import org.matrix.android.sdk.api.MatrixConfiguration
import org.matrix.android.sdk.api.auth.data.Credentials
import org.matrix.android.sdk.api.auth.data.HomeServerConnectionConfig
import org.matrix.android.sdk.api.auth.data.SessionParams
import org.matrix.android.sdk.api.auth.data.sessionId
import org.matrix.android.sdk.api.crypto.MXCryptoConfig
import org.matrix.android.sdk.api.session.EventStreamService
import org.matrix.android.sdk.api.session.Session
import org.matrix.android.sdk.api.session.SessionLifecycleObserver
import org.matrix.android.sdk.api.session.ToDeviceService
import org.matrix.android.sdk.api.session.accountdata.EncryptedAccountDataService
import org.matrix.android.sdk.api.session.accountdata.SessionAccountDataService
import org.matrix.android.sdk.api.session.events.EventService
import org.matrix.android.sdk.api.session.homeserver.HomeServerCapabilitiesService
import org.matrix.android.sdk.api.session.openid.OpenIdService
import org.matrix.android.sdk.api.session.permalinks.PermalinkService
import org.matrix.android.sdk.api.session.securestorage.SharedSecretStorageService
import org.matrix.android.sdk.api.session.typing.TypingUsersTracker
import org.matrix.android.sdk.api.util.md5
import org.matrix.android.sdk.internal.crypto.dehydration.DehydratedDeviceLoader
import org.matrix.android.sdk.internal.crypto.secrets.DefaultSharedSecretStorageService
import org.matrix.android.sdk.internal.crypto.tasks.DefaultRedactEventTask
import org.matrix.android.sdk.internal.crypto.tasks.RedactEventTask
import org.matrix.android.sdk.internal.database.EventInsertLiveObserver
import org.matrix.android.sdk.internal.database.sql.SessionSqlDatabase
import org.matrix.android.sdk.internal.database.sqldelight.SqlDriverFactory
import org.matrix.android.sdk.internal.database.sqldelight.newDatabaseDispatcher
import org.matrix.android.sdk.internal.di.Authenticated
import org.matrix.android.sdk.internal.di.CacheDirectory
import org.matrix.android.sdk.internal.di.DeviceId
import org.matrix.android.sdk.internal.di.FilesDirectory
import org.matrix.android.sdk.internal.di.LinkPreview
import org.matrix.android.sdk.internal.di.SessionDatabase
import org.matrix.android.sdk.internal.di.SessionDatabaseRead
import org.matrix.android.sdk.internal.di.SessionDatabaseTimeline
import org.matrix.android.sdk.internal.di.SessionDownloadsDirectory
import org.matrix.android.sdk.internal.di.SessionFilesDirectory
import org.matrix.android.sdk.internal.di.SessionId
import org.matrix.android.sdk.internal.di.SessionRustFilesDirectory
import org.matrix.android.sdk.internal.di.Unauthenticated
import org.matrix.android.sdk.internal.di.UnauthenticatedWithCertificate
import org.matrix.android.sdk.internal.di.UnauthenticatedWithCertificateWithProgress
import org.matrix.android.sdk.internal.di.UserId
import org.matrix.android.sdk.internal.di.UserMd5
import org.matrix.android.sdk.internal.network.DefaultNetworkConnectivityChecker
import org.matrix.android.sdk.internal.network.GlobalErrorHandler
import org.matrix.android.sdk.internal.network.GlobalErrorReceiver
import org.matrix.android.sdk.internal.network.HomeServerFallbackInterceptor
import org.matrix.android.sdk.internal.network.NetworkCallbackStrategy
import org.matrix.android.sdk.internal.network.NetworkConnectivityChecker
import org.matrix.android.sdk.internal.network.RetrofitFactory
import org.matrix.android.sdk.internal.network.httpclient.addAccessTokenInterceptor
import org.matrix.android.sdk.internal.network.httpclient.addSocketFactory
import org.matrix.android.sdk.internal.network.httpclient.applyMatrixConfiguration
import org.matrix.android.sdk.internal.network.interceptors.CurlLoggingInterceptor
import org.matrix.android.sdk.internal.network.token.AccessTokenProvider
import org.matrix.android.sdk.internal.network.token.HomeserverAccessTokenProvider
import org.matrix.android.sdk.internal.platform.NetworkCallbackStrategyFactory
import org.matrix.android.sdk.internal.session.call.CallEventProcessor
import org.matrix.android.sdk.internal.session.download.DownloadProgressInterceptor
import org.matrix.android.sdk.internal.session.events.DefaultEventService
import org.matrix.android.sdk.internal.session.homeserver.DefaultHomeServerCapabilitiesService
import org.matrix.android.sdk.internal.session.media.DefaultIsAuthenticatedMediaSupported
import org.matrix.android.sdk.internal.session.media.PublicHostDns
import org.matrix.android.sdk.internal.session.openid.DefaultOpenIdService
import org.matrix.android.sdk.internal.session.permalinks.DefaultPermalinkService
import org.matrix.android.sdk.internal.session.profile.ExtendedProfileCache
import org.matrix.android.sdk.internal.session.profile.ProfileOverridesLoader
import org.matrix.android.sdk.internal.session.room.EventRelationsAggregationProcessor
import org.matrix.android.sdk.internal.session.room.aggregation.poll.DefaultPollAggregationProcessor
import org.matrix.android.sdk.internal.session.room.aggregation.poll.PollAggregationProcessor
import org.matrix.android.sdk.internal.session.room.create.RoomCreateEventProcessor
import org.matrix.android.sdk.internal.session.room.location.LiveLocationShareRedactionEventProcessor
import org.matrix.android.sdk.internal.session.room.prune.RedactionEventProcessor
import org.matrix.android.sdk.internal.session.room.read.ReadReceiptQueue
import org.matrix.android.sdk.internal.session.room.redaction.RedactedContentStore
import org.matrix.android.sdk.internal.session.room.send.queue.EventSenderProcessor
import org.matrix.android.sdk.internal.session.room.send.queue.EventSenderProcessorCoroutine
import org.matrix.android.sdk.internal.session.room.tombstone.RoomTombstoneEventProcessor
import org.matrix.android.sdk.internal.session.search.index.EventIndexStore
import org.matrix.android.sdk.internal.session.search.index.EventIndexer
import org.matrix.android.sdk.internal.session.typing.DefaultTypingUsersTracker
import org.matrix.android.sdk.internal.session.user.accountdata.DefaultEncryptedAccountDataService
import org.matrix.android.sdk.internal.session.user.accountdata.DefaultSessionAccountDataService
import retrofit2.Retrofit
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier

@Qualifier
@Retention(AnnotationRetention.RUNTIME)
internal annotation class MockHttpInterceptor

@Module
internal abstract class SessionModule {

    @Module
    companion object {
        internal fun getKeyAlias(userMd5: String) = "session_db_$userMd5"

        /**
         * Rules:
         * Annotate methods with @SessionScope only the @Provides annotated methods with computation and logic.
         */

        @JvmStatic
        @Provides
        fun providesHomeServerConnectionConfig(sessionParams: SessionParams): HomeServerConnectionConfig {
            return sessionParams.homeServerConnectionConfig
        }

        @JvmStatic
        @Provides
        fun providesCredentials(sessionParams: SessionParams): Credentials {
            return sessionParams.credentials
        }

        @JvmStatic
        @UserId
        @Provides
        @SessionScope
        fun providesUserId(credentials: Credentials): String {
            return credentials.userId
        }

        @JvmStatic
        @DeviceId
        @Provides
        fun providesDeviceId(credentials: Credentials): String {
            return credentials.deviceId
        }

        @JvmStatic
        @UserMd5
        @Provides
        @SessionScope
        fun providesUserMd5(@UserId userId: String): String {
            return userId.md5()
        }

        @JvmStatic
        @SessionId
        @Provides
        @SessionScope
        fun providesSessionId(credentials: Credentials): String {
            return credentials.sessionId()
        }

        @JvmStatic
        @Provides
        @SessionFilesDirectory
        @SessionScope
        fun providesFilesDir(
                @UserMd5 userMd5: String,
                @SessionId sessionId: String,
                @FilesDirectory filesDir: File,
        ): File {
            // Temporary code for migration
            val old = File(filesDir, userMd5)
            if (old.exists()) {
                old.renameTo(File(filesDir, sessionId))
            }

            return File(filesDir, sessionId)
        }

        @JvmStatic
        @Provides
        @SessionRustFilesDirectory
        @SessionScope
        fun providesRustCryptoFilesDir(
                @SessionFilesDirectory parent: File,
        ): File {
            return File(parent, "rustFlavor")
        }

        @JvmStatic
        @Provides
        @SessionDownloadsDirectory
        fun providesDownloadsCacheDir(
                @SessionId sessionId: String,
                @CacheDirectory cacheFile: File
        ): File {
            return File(cacheFile, "downloads/$sessionId")
        }

        @JvmStatic
        @Provides
        @SessionDatabase
        @SessionScope
        fun providesSessionSqlDriver(
                @SessionFilesDirectory directory: File,
                driverFactory: SqlDriverFactory,
        ): SqlDriver {
            val driver = driverFactory.create(SessionSqlDatabase.Schema, File(directory, "session_store.db"))
            // Indexes added after the schema shipped: a version bump would drop-and-recreate the DB
            // (full re-sync), so additive indexes are applied idempotently here instead.
            driver.execute(null, "CREATE INDEX IF NOT EXISTS event_room_event ON event(room_id, event_id)", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS timeline_event_room_event ON timeline_event(room_id, event_id)", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS event_room_thread ON event(room_id, root_thread_event_id)", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS room_member_summary_room_user ON room_member_summary(room_id, user_id)", 0)
            addTimelineEventSeq(driver)
            return driver
        }

        // timeline_event.seq postdates shipped databases. The ordering index is created last, so its
        // presence also says the backfill finished.
        internal fun addTimelineEventSeq(driver: SqlDriver) {
            val hasSeq = driver.executeQuery(null, "PRAGMA table_info(timeline_event)", { cursor ->
                var found = false
                while (cursor.next().value) if (cursor.getString(1) == "seq") found = true
                QueryResult.Value(found)
            }, 0).value
            if (!hasSeq) driver.execute(null, "ALTER TABLE timeline_event ADD COLUMN seq INTEGER NOT NULL DEFAULT 0", 0)
            val backfilled = driver.executeQuery(
                    null,
                    "SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'timeline_event_chunk_seq_order'",
                    { cursor -> QueryResult.Value(cursor.next().value) },
                    0,
            ).value
            if (backfilled) return
            // Insertion order: right for everything sync wrote, which is where same-millisecond runs come from.
            driver.execute(null, "UPDATE timeline_event SET seq = id", 0)
            driver.execute(null, "DROP INDEX IF EXISTS timeline_event_chunk_order", 0)
            driver.execute(null, "DROP INDEX IF EXISTS timeline_event_room_order", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS timeline_event_seq ON timeline_event(seq)", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS timeline_event_room_seq_order ON timeline_event(room_id, ts, seq)", 0)
            driver.execute(null, "CREATE INDEX IF NOT EXISTS timeline_event_chunk_seq_order ON timeline_event(chunk_id, ts, seq)", 0)
        }

        @JvmStatic
        @Provides
        @SessionDatabase
        @SessionScope
        fun providesSessionSqlDatabase(@SessionDatabase driver: SqlDriver): SessionSqlDatabase {
            return SessionSqlDatabase(driver)
        }

        @JvmStatic
        @Provides
        @SessionDatabase
        @SessionScope
        fun providesSessionDbDispatcher(): CoroutineDispatcher {
            return newDatabaseDispatcher("matrix-session-db")
        }

        @JvmStatic
        @Provides
        @SessionDatabaseRead
        @SessionScope
        fun providesSessionDbReadDispatcher(): CoroutineDispatcher {
            return newDatabaseDispatcher("matrix-session-db-read")
        }

        @JvmStatic
        @Provides
        @SessionDatabaseTimeline
        @SessionScope
        fun providesSessionDbTimelineDispatcher(): CoroutineDispatcher {
            return newDatabaseDispatcher("matrix-session-db-tl")
        }

        @JvmStatic
        @Provides
        @SessionScope
        @UnauthenticatedWithCertificate
        fun providesOkHttpClientWithCertificate(
                @Unauthenticated okHttpClient: OkHttpClient,
                homeServerConnectionConfig: HomeServerConnectionConfig,
                homeServerFallbackInterceptor: HomeServerFallbackInterceptor,
        ): OkHttpClient {
            return okHttpClient
                    .newBuilder()
                    .addSocketFactory(homeServerConnectionConfig)
                    .addInterceptor(homeServerFallbackInterceptor)
                    .build()
        }

        @JvmStatic
        @Provides
        @SessionScope
        @LinkPreview
        fun providesLinkPreviewOkHttpClient(@Unauthenticated okHttpClient: OkHttpClient): OkHttpClient {
            return okHttpClient
                    .newBuilder()
                    // A page we preview is arbitrary and untrusted: no credential goes to it, it may not
                    // point us at the phone's own network, and it does not get to hold a connection open.
                    .dns(PublicHostDns())
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(10, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
        }

        @JvmStatic
        @Provides
        @SessionScope
        @Authenticated
        fun providesOkHttpClient(
                @UnauthenticatedWithCertificate okHttpClient: OkHttpClient,
                @Authenticated accessTokenProvider: AccessTokenProvider,
                @SessionId sessionId: String,
                @MockHttpInterceptor testInterceptor: TestInterceptor?,
                matrixConfiguration: MatrixConfiguration,
        ): OkHttpClient {
            return okHttpClient
                    .newBuilder()
                    .addAccessTokenInterceptor(accessTokenProvider)
                    .apply {
                        if (testInterceptor != null) {
                            testInterceptor.sessionId = sessionId
                            addInterceptor(testInterceptor)
                        }
                    }
                    .applyMatrixConfiguration(matrixConfiguration)
                    .build()
        }

        @JvmStatic
        @Provides
        @SessionScope
        @UnauthenticatedWithCertificateWithProgress
        fun providesProgressOkHttpClient(
                @UnauthenticatedWithCertificate okHttpClient: OkHttpClient,
                downloadProgressInterceptor: DownloadProgressInterceptor,
                matrixConfiguration: MatrixConfiguration,
        ): OkHttpClient {
            return okHttpClient
                    .newBuilder()
                    .apply {
                        // Remove the previous CurlLoggingInterceptor, to add it after the downloadProgressInterceptor
                        val existingCurlInterceptors = interceptors().filterIsInstance<CurlLoggingInterceptor>()
                        interceptors().removeAll(existingCurlInterceptors)

                        addInterceptor(downloadProgressInterceptor)

                        // Re add eventually the curl logging interceptors
                        existingCurlInterceptors.forEach {
                            addInterceptor(it)
                        }
                    }
                    .applyMatrixConfiguration(matrixConfiguration)
                    .build()
        }

        @JvmStatic
        @Provides
        @SessionScope
        fun providesRetrofit(
                @Authenticated okHttpClient: Lazy<OkHttpClient>,
                sessionParams: SessionParams,
                retrofitFactory: RetrofitFactory
        ): Retrofit {
            var uri = sessionParams.homeServerConnectionConfig.homeServerUriBase
            if (uri == "http://localhost:8080") {
                uri = "http://10.0.2.2:8080"
            } else if (uri == "http://localhost:8081") {
                uri = "http://10.0.2.2:8081"
            }
            return retrofitFactory
                    .create(okHttpClient, uri)
        }

        @JvmStatic
        @Provides
        @SessionScope
        fun providesNetworkCallbackStrategy(networkCallbackStrategyFactory: NetworkCallbackStrategyFactory): NetworkCallbackStrategy {
            return networkCallbackStrategyFactory.create()
        }

        @JvmStatic
        @Provides
        @SessionScope
        fun providesMxCryptoConfig(matrixConfiguration: MatrixConfiguration): MXCryptoConfig {
            return matrixConfiguration.cryptoConfig
        }
    }

    @Binds
    @Authenticated
    abstract fun bindAccessTokenProvider(provider: HomeserverAccessTokenProvider): AccessTokenProvider

    @Binds
    abstract fun bindSession(session: DefaultSession): Session

    @Binds
    @IntoSet
    abstract fun bindSessionDatabaseReleaser(releaser: SessionDatabaseReleaser): SessionReleasable

    @Binds
    @IntoSet
    abstract fun bindEventIndexStoreReleasable(store: EventIndexStore): SessionReleasable

    @Binds
    @IntoSet
    abstract fun bindRedactedContentStoreReleasable(store: RedactedContentStore): SessionReleasable

    @Binds
    abstract fun bindGlobalErrorReceiver(handler: GlobalErrorHandler): GlobalErrorReceiver

    @Binds
    abstract fun bindNetworkConnectivityChecker(checker: DefaultNetworkConnectivityChecker): NetworkConnectivityChecker

    @Binds
    @IntoSet
    abstract fun bindEventRedactionProcessor(processor: RedactionEventProcessor): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindLiveLocationShareRedactionEventProcessor(processor: LiveLocationShareRedactionEventProcessor): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindEventRelationsAggregationProcessor(processor: EventRelationsAggregationProcessor): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindCallEventProcessor(processor: CallEventProcessor): EventInsertLiveProcessor

    @Binds
    abstract fun bindEventService(service: DefaultEventService): EventService

    @Binds
    @IntoSet
    abstract fun bindRoomTombstoneEventProcessor(processor: RoomTombstoneEventProcessor): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindRoomCreateEventProcessor(processor: RoomCreateEventProcessor): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindEventInsertObserver(observer: EventInsertLiveObserver): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindIsMediaAuthenticated(observer: DefaultIsAuthenticatedMediaSupported): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindSessionCoroutineScopeHolder(holder: SessionCoroutineScopeHolder): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindEventIndexerAsSessionLifecycleObserver(indexer: EventIndexer): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindProfileOverridesLoader(loader: ProfileOverridesLoader): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindExtendedProfileCache(cache: ExtendedProfileCache): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindDehydratedDeviceLoader(loader: DehydratedDeviceLoader): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindEventIndexerAsEventInsertLiveProcessor(indexer: EventIndexer): EventInsertLiveProcessor

    @Binds
    @IntoSet
    abstract fun bindEventSenderProcessorAsSessionLifecycleObserver(processor: EventSenderProcessorCoroutine): SessionLifecycleObserver

    @Binds
    @IntoSet
    abstract fun bindReadReceiptQueueAsSessionLifecycleObserver(queue: ReadReceiptQueue): SessionLifecycleObserver

    @Binds
    abstract fun bindHomeServerCapabilitiesService(service: DefaultHomeServerCapabilitiesService): HomeServerCapabilitiesService

    @Binds
    abstract fun bindSessionAccountDataService(service: DefaultSessionAccountDataService): SessionAccountDataService

    @Binds
    abstract fun bindEncryptedAccountDataService(service: DefaultEncryptedAccountDataService): EncryptedAccountDataService

    @Binds
    abstract fun bindSharedSecretStorageService(service: DefaultSharedSecretStorageService): SharedSecretStorageService

    @Binds
    abstract fun bindPermalinkService(service: DefaultPermalinkService): PermalinkService

    @Binds
    abstract fun bindOpenIdTokenService(service: DefaultOpenIdService): OpenIdService

    @Binds
    abstract fun bindToDeviceService(service: DefaultToDeviceService): ToDeviceService

    @Binds
    abstract fun bindEventStreamService(service: DefaultEventStreamService): EventStreamService

    @Binds
    abstract fun bindTypingUsersTracker(tracker: DefaultTypingUsersTracker): TypingUsersTracker

    @Binds
    abstract fun bindRedactEventTask(task: DefaultRedactEventTask): RedactEventTask

    @Binds
    abstract fun bindEventSenderProcessor(processor: EventSenderProcessorCoroutine): EventSenderProcessor

    @Binds
    abstract fun bindPollAggregationProcessor(processor: DefaultPollAggregationProcessor): PollAggregationProcessor
}
