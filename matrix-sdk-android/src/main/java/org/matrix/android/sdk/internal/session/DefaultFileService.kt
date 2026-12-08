/*
 * Copyright 2020 The Matrix.org Foundation C.I.C.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.matrix.android.sdk.internal.session

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.matrix.android.sdk.api.MatrixCoroutineDispatchers
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.debug.DiagnosticContext
import org.matrix.android.sdk.api.debug.OperationDiagnostics
import org.matrix.android.sdk.api.debug.StorageDiagnostics
import org.matrix.android.sdk.api.failure.Failure
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.content.ContentUrlResolver
import org.matrix.android.sdk.api.session.crypto.attachments.ElementToDecrypt
import org.matrix.android.sdk.api.session.crypto.model.EncryptedFileInfo
import org.matrix.android.sdk.api.session.file.FileService
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.api.util.md5
import org.matrix.android.sdk.internal.crypto.attachments.MXEncryptedAttachments
import org.matrix.android.sdk.internal.di.Authenticated
import org.matrix.android.sdk.internal.di.SessionDownloadsDirectory
import org.matrix.android.sdk.internal.di.UnauthenticatedWithCertificateWithProgress
import org.matrix.android.sdk.internal.network.httpclient.addAuthenticationHeader
import org.matrix.android.sdk.internal.network.token.AccessTokenProvider
import org.matrix.android.sdk.internal.session.content.UploadedMediaCache
import org.matrix.android.sdk.internal.session.content.VideoCompressor
import org.matrix.android.sdk.internal.session.content.isBelowCompressionThreshold
import org.matrix.android.sdk.internal.session.content.uploadVideoBitrate
import org.matrix.android.sdk.internal.session.download.DownloadProgressInterceptor.Companion.DOWNLOAD_PROGRESS_INTERCEPTOR_HEADER
import org.matrix.android.sdk.internal.util.file.AtomicFileCreator
import org.matrix.android.sdk.internal.util.file.safeFileName
import org.matrix.android.sdk.internal.util.time.Clock
import org.matrix.android.sdk.internal.util.writeToFile
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

// Session-scoped: every Room built its own instance, re-running the legacy cleanup and splitting the
// in-flight download dedup and local-file cache per room.
@SessionScope
internal class DefaultFileService @Inject constructor(
        private val context: Context,
        @SessionDownloadsDirectory
        private val sessionCacheDirectory: File,
        private val contentUrlResolver: ContentUrlResolver,
        @UnauthenticatedWithCertificateWithProgress
        private val okHttpClient: OkHttpClient,
        private val coroutineDispatchers: MatrixCoroutineDispatchers,
        private val clock: Clock,
        @Authenticated private val accessTokenProvider: AccessTokenProvider,
        private val fileUploader: org.matrix.android.sdk.internal.session.content.FileUploader,
        private val imageCompressor: org.matrix.android.sdk.internal.session.content.ImageCompressor,
        private val videoCompressor: VideoCompressor,
        private val pendingMediaUploadRegistry: org.matrix.android.sdk.internal.session.content.PendingMediaUploadRegistry,
        private val taskExecutor: org.matrix.android.sdk.internal.task.TaskExecutor,
        private val lightweightSettingsStorage: LightweightSettingsStorage,
) : FileService, UploadedMediaCache {

    private val uploadCacheLock = Any()

    override suspend fun uploadFile(uri: String, fileName: String?, mimeType: String?): String {
        return fileUploader.uploadFromUri(uri, fileName, mimeType).contentUri
    }

    override suspend fun uploadEncryptedFile(uri: String, fileName: String?, mimeType: String?): EncryptedFileInfo {
        return withContext(coroutineDispatchers.io) {
            val encrypted = File.createTempFile("encrypted_upload", null, context.cacheDir)
            fileUploader.withPreparedUploadFile(uri) { source ->
                try {
                    val info = source.inputStream().use {
                        MXEncryptedAttachments.encrypt(it, encrypted, clock) { _, _ -> }
                    }
                    info.copy(url = fileUploader.uploadFile(encrypted, fileName, mimeType).contentUri)
                } finally {
                    StorageDiagnostics.delete(encrypted, "upload-encrypted-temporary")
                }
            }
        }
    }

    override suspend fun compressImageForUpload(uri: String, mimeType: String?, maxDimension: Int): FileService.CompressedImageResult {
        val diagnosticSpan = OperationDiagnostics.start("STORAGEDBG", "image-compression")
        try {
            return withContext(coroutineDispatchers.io) {
                val workingFile = File.createTempFile("compress", null, context.cacheDir).also { dest ->
                    context.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: throw IOException("Cannot open $uri")
                }
                val compressed = imageCompressor.compress(workingFile, maxDimension, maxDimension)
                // Never upload a re-encode that came out larger than the source; delete the temp file we don't keep
                // (the kept one is a cache file the caller deletes once the upload finishes).
                if (compressed.file != workingFile && compressed.file.length() >= workingFile.length()) {
                    StorageDiagnostics.delete(compressed.file, "compression-discard")
                    FileService.CompressedImageResult(Uri.fromFile(workingFile).toString(), mimeType)
                } else {
                    if (compressed.file != workingFile) StorageDiagnostics.delete(workingFile, "compression-source")
                    FileService.CompressedImageResult(Uri.fromFile(compressed.file).toString(), compressed.mimeType ?: mimeType)
                }
            }
        } catch (diagnosticFailure: Throwable) {
            diagnosticSpan?.fail(diagnosticFailure)
            throw diagnosticFailure
        } finally {
            diagnosticSpan?.finish("completed")
        }
    }

    override suspend fun estimateUploadSize(attachment: ContentAttachmentData): Long? = withContext(coroutineDispatchers.io) {
        val sourceSize = attachment.size.takeIf { it > 0 }
        // Mirrors UploadContentTaskBody's compressThisOne for a send that compresses.
        if (attachment.keepOriginalSize && !attachment.hasCustomCompression) return@withContext sourceSize
        when (attachment.type) {
            ContentAttachmentData.Type.IMAGE -> if (attachment.getSafeMimeType() == MimeTypes.Svg) null else withImageSource(attachment) { workingFile ->
                if (lightweightSettingsStorage.isBelowCompressionThreshold(attachment) { workingFile }) return@withImageSource workingFile.length()
                val compressed = imageCompressor.compress(workingFile, attachment)
                compressed.file.length().also { if (compressed.file != workingFile) StorageDiagnostics.delete(compressed.file, "compression-discard") }
            }
            ContentAttachmentData.Type.VIDEO -> if (lightweightSettingsStorage.isBelowCompressionThreshold(attachment)) {
                sourceSize
            } else videoCompressor.estimateSize(
                    Uri.parse(attachment.queryUri),
                    attachment.size,
                    frameRate = attachment.compressionFrameRate,
                    targetBitrate = attachment.uploadVideoBitrate,
                    explicit = attachment.compressionExplicit,
            ).takeIf { it > 0 }
            else -> sourceSize
        }
    }

    override suspend fun canAdjustPhotoQuality(attachment: ContentAttachmentData): Boolean = withContext(coroutineDispatchers.io) {
        if (attachment.getSafeMimeType() == MimeTypes.Jpeg) {
            val isJpeg = try {
                context.contentResolver.openInputStream(Uri.parse(attachment.queryUri))?.use {
                    it.read() == 0xff && it.read() == 0xd8 && it.read() == 0xff
                }
            } catch (e: java.io.IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
            if (isJpeg == true) return@withContext true
        }
        withImageSource(attachment) { imageCompressor.canAdjustPhotoQuality(it, attachment) } ?: false
    }

    private suspend fun <T> withImageSource(attachment: ContentAttachmentData, block: suspend (File) -> T): T? {
        var workingFile: File? = null
        return try {
            workingFile = File.createTempFile("estimate", null, context.cacheDir)
            context.contentResolver.openInputStream(Uri.parse(attachment.queryUri))?.use { input ->
                workingFile.outputStream().use { input.copyTo(it) }
            } ?: return null
            block(workingFile)
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            Timber.w(failure, "Could not inspect the upload image")
            null
        } finally {
            workingFile?.let { StorageDiagnostics.delete(it, "compression-source") }
        }
    }

    // Legacy folder, will be deleted
    private val legacyFolder = File(sessionCacheDirectory, "MF")

    // Folder to store downloaded files (not decrypted)
    private val downloadFolder = File(sessionCacheDirectory, "F")

    // Folder to store decrypted files
    private val decryptedFolder = File(downloadFolder, "D")

    init {
        // Clear the legacy downloaded files
        StorageDiagnostics.delete(legacyFolder, "legacy-cache-cleanup", recursive = true)
    }

    /**
     * Retain ongoing downloads to avoid re-downloading and already downloading file
     * map of mxCurl to callbacks.
     */
    private val ongoing = mutableMapOf<String, CompletableDeferred<File>>()

    /**
     * Download file in the cache folder, and eventually decrypt it.
     * TODO looks like files are copied 3 times
     */
    override suspend fun downloadFile(
            fileName: String,
            mimeType: String?,
            url: String?,
            elementToDecrypt: ElementToDecrypt?
    ): File {
        url ?: throw IllegalArgumentException("url is null")

        DebugLog.i {
            val caller = Throwable().stackTrace
                    .filter { !it.className.startsWith("org.matrix.android.sdk.internal.session.DefaultFileService") && !it.className.startsWith("kotlin") }
                    .take(4)
                    .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            "MEDIADBG download request url=$url caller=$caller"
        }

        val deferred: CompletableDeferred<File>
        val isOwner: Boolean
        synchronized(ongoing) {
            val existing = ongoing[url]
            if (existing != null) {
                DebugLog.i { "MEDIADBG download attach to ongoing url=$url (${ongoing.size} in flight)" }
                deferred = existing
                isOwner = false
            } else {
                deferred = CompletableDeferred()
                ongoing[url] = deferred
                isOwner = true
            }
        }

        if (isOwner) {
            // Run in the session scope: all requests for this url share this one download, so a
            // cancelled requester (e.g. a recycled timeline view) must neither cancel the others
            // nor strand the ongoing entry, which would block even cache hits for this url forever.
            val job = taskExecutor.executorScope.launch(coroutineDispatchers.io + DiagnosticContext.context("media-download")) {
                val result = runCatching {
                    // Watchdog: whatever goes wrong below, the entry must eventually resolve.
                    withTimeout(DOWNLOAD_TIMEOUT_MS) {
                        performDownload(fileName, mimeType, url, elementToDecrypt)
                    }
                }
                DebugLog.i { "MEDIADBG download settled url=$url ok=${result.isSuccess} err=${result.exceptionOrNull()}" }
                // Remove before completing, so a caller arriving right after a failure starts a
                // fresh download instead of attaching to the stale failed deferred.
                synchronized(ongoing) { ongoing.remove(url) }
                deferred.completeWith(result)
            }
            job.invokeOnCompletion { cause ->
                synchronized(ongoing) { ongoing.remove(url) }
                if (deferred.isActive) {
                    deferred.completeExceptionally(cause ?: IllegalStateException("Download ended without a result"))
                }
            }
        }

        return deferred.await()
    }

    private suspend fun performDownload(
            fileName: String,
            mimeType: String?,
            url: String,
            elementToDecrypt: ElementToDecrypt?
    ): File {
        val diagnosticSpan = OperationDiagnostics.start("STORAGEDBG", "download-file")
        try {
            var atomicFileDownload: AtomicFileCreator? = null
            var atomicFileDecrypt: AtomicFileCreator? = null

            val result = runCatching {
                val cachedFiles = withContext(coroutineDispatchers.io) {
                    if (!decryptedFolder.exists()) {
                        decryptedFolder.mkdirs()
                    }

                    // ensure we use unique file name by using URL (mapped to suitable file name)
                    // Also we need to add extension for the FileProvider, if not it lot's of app that it's
                    // shared with will not function well (even if mime type is passed in the intent)
                    val cachedFiles = getFiles(url, fileName, mimeType, elementToDecrypt != null)

                    // MSC2246: our own media whose bytes are still uploading. Asking the homeserver for it
                    // would stall until the upload lands and then time out, so serve the local copy. Written
                    // to the decrypted slot: the registry holds plaintext, which is what callers want here.
                    synchronized(uploadCacheLock) {
                        pendingMediaUploadRegistry.getLocalFile(url)?.let { pending ->
                            val target = cachedFiles.getClearFile()
                            cacheUploadFile(pending, target)
                            DebugLog.i { "UPLOADPREVIEW pending media cached url=$url source=${pending.path} stable=${target.path}" }
                            return@withContext cachedFiles
                        }
                    }

                    if (!cachedFiles.file.exists()) {
                        DebugLog.i { "STORAGEDBG cache-miss ${StorageDiagnostics.state(cachedFiles.file)}" }
                        val resolvedMethod = contentUrlResolver.resolveForDownload(url, elementToDecrypt) ?: throw IllegalArgumentException("url is null")

                        val request = when (resolvedMethod) {
                            is ContentUrlResolver.ResolvedMethod.GET -> {
                                val requestBuilder = Request.Builder()
                                        .url(resolvedMethod.url)
                                        .header(DOWNLOAD_PROGRESS_INTERCEPTOR_HEADER, url)

                                if (contentUrlResolver.requiresAuthentication(resolvedMethod.url)) {
                                    val accessToken = accessTokenProvider.getToken()
                                    requestBuilder.addAuthenticationHeader(accessToken)
                                }
                                requestBuilder.build()
                            }

                            is ContentUrlResolver.ResolvedMethod.POST -> {
                                Request.Builder()
                                        .url(resolvedMethod.url)
                                        .header(DOWNLOAD_PROGRESS_INTERCEPTOR_HEADER, url)
                                        .post(RequestBody.create(MediaType.parse("application/json"), resolvedMethod.jsonBody))
                                        .build()
                            }
                        }

                        val httpStartedAt = System.currentTimeMillis()
                        DebugLog.i { "MEDIADBG download http start url=$url method=${request.method()} resolved=${request.url()}" }
                        val response = try {
                            okHttpClient.newCall(request).execute()
                        } catch (failure: Throwable) {
                            DebugLog.w(failure) { "MEDIADBG download http threw after ${System.currentTimeMillis() - httpStartedAt}ms url=$url" }
                            throw if (failure is IOException) {
                                Failure.NetworkConnection(failure)
                            } else {
                                failure
                            }
                        }

                        DebugLog.i { "MEDIADBG download http ${response.code()} after ${System.currentTimeMillis() - httpStartedAt}ms " +
                                        "length=${response.body()?.contentLength()} type=${response.header("Content-Type")} url=$url" }
                        if (!response.isSuccessful) {
                            // Deliberately not OtherServerError: that is formatted for homeserver API
                            // calls, so a media 404 would surface to the user as "homeserver not found"
                            // and anything else as a raw exception string. The status is kept in the
                            // message for logs only.
                            throw Failure.NetworkConnection(IOException("HTTP ${response.code()}"))
                        }

                        val source = response.body()?.source() ?: throw Failure.NetworkConnection(IOException())

                        DebugLog.i { "STORAGEDBG download-target ${StorageDiagnostics.state(cachedFiles.file, response.body()?.contentLength())}" }
                        Timber.v("Response size ${response.body()?.contentLength()} - Stream available: ${!source.exhausted()}")

                        // Write the file to cache (encrypted version if the file is encrypted)
                        // Write to a part file first, so if we abort before done, we don't have a broken cached file
                        val atomicFileCreator = AtomicFileCreator(cachedFiles.file).also { atomicFileDownload = it }
                        writeToFile(source.inputStream(), atomicFileCreator.partFile)
                        response.close()
                        atomicFileCreator.commit()
                        DebugLog.i { "STORAGEDBG cache-written ${StorageDiagnostics.state(cachedFiles.file, response.body()?.contentLength())}" }
                        // Remember the server-advertised filename so getServerFileName can answer on cache hits.
                        parseContentDispositionFilename(response.header("Content-Disposition"))?.let { name ->
                            runCatching { File(cachedFiles.file.parentFile, SERVER_FILENAME_SIDECAR).writeText(name) }
                                    .onFailure { failure -> DebugLog.w { "STORAGEDBG filename-metadata-write-failed error=${failure.javaClass.simpleName}" } }
                        }
                    } else {
                        DebugLog.i { "MEDIADBG download cache hit url=$url file=${cachedFiles.file.length()}b" }
                    }
                    cachedFiles
                }

                // Decrypt if necessary. On the IO dispatcher: several callers invoke downloadFile from a
                // main-dispatcher scope, and streaming AES over a whole video on the main thread froze the UI.
                if (cachedFiles.decryptedFile != null) {
                    withContext(coroutineDispatchers.io) {
                        if (!cachedFiles.decryptedFile.exists()) {
                            Timber.v("## FileService: decrypt file")
                            // Ensure the parent folder exists
                            cachedFiles.decryptedFile.parentFile?.mkdirs()
                            // Write to a part file first, so if we abort before done, we don't have a broken cached file
                            val atomicFileCreator = AtomicFileCreator(cachedFiles.decryptedFile).also { atomicFileDecrypt = it }
                            val decryptSuccess = cachedFiles.file.inputStream().use { inputStream ->
                                atomicFileCreator.partFile.outputStream().buffered().use { outputStream ->
                                    MXEncryptedAttachments.decryptAttachment(
                                            inputStream,
                                            elementToDecrypt,
                                            outputStream,
                                            clock
                                    )
                                }
                            }
                            atomicFileCreator.commit()
                            DebugLog.i { "MEDIADBG download decrypted ok=$decryptSuccess url=$url" }
                            if (!decryptSuccess) {
                                throw IllegalStateException("Decryption error")
                            }
                        } else {
                            DebugLog.i { "MEDIADBG download decrypted cache hit url=$url file=${cachedFiles.decryptedFile.length()}b" }
                        }
                    }
                    cachedFiles.decryptedFile
                } else {
                    // Clear file
                    cachedFiles.file
                }
            }

            result.onFailure {
                atomicFileDownload?.cancel()
                atomicFileDecrypt?.cancel()
            }
            result.onSuccess { invalidateLocalFileCache() }

            return result.getOrThrow()
        } catch (diagnosticFailure: Throwable) {
            diagnosticSpan?.fail(diagnosticFailure)
            throw diagnosticFailure
        } finally {
            diagnosticSpan?.finish("completed")
        }
    }

    override fun getServerFileName(url: String?): String? {
        url ?: return null
        return runCatching {
            File(downloadFolder, "${url.md5()}/$SERVER_FILENAME_SIDECAR")
                    .takeIf { it.exists() }
                    ?.readText()
                    ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    // RFC 6266: prefer the RFC 5987 `filename*=charset''percent-encoded` form, then the quoted and
    // bare `filename=` forms. The result is a display name, so strip any path components.
    private fun parseContentDispositionFilename(header: String?): String? {
        header ?: return null
        val raw = Regex("""filename\*\s*=\s*[Uu][Tt][Ff]-8''([^;]+)""").find(header)?.groupValues?.get(1)?.trim()
                ?.let { encoded -> runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrNull() }
                ?: Regex("""filename\s*=\s*"([^"]*)"""").find(header)?.groupValues?.get(1)
                ?: Regex("""filename\s*=\s*([^;]+)""").find(header)?.groupValues?.get(1)?.trim()
        return raw
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.filterNot { it.isISOControl() }
                ?.takeIf { it.isNotBlank() }
    }

    override fun storeDataFor(
            mxcUrl: String,
            filename: String?,
            mimeType: String?,
            originalFile: File,
            encryptedFile: File?
    ) = synchronized(uploadCacheLock) {
        val files = getFiles(mxcUrl, filename, mimeType, encryptedFile != null)
        if (encryptedFile != null) {
            // We switch the two files here, original file it the decrypted file
            files.decryptedFile?.let { cacheUploadFile(originalFile, it) }
            cacheUploadFile(encryptedFile, files.file)
        } else {
            // Just copy the original file
            cacheUploadFile(originalFile, files.file)
        }
        DebugLog.i { "UPLOADPREVIEW upload cache stored url=$mxcUrl source=${originalFile.path} stable=${files.getClearFile().path}" }
        invalidateLocalFileCache()
    }

    private fun cacheUploadFile(source: File, target: File) {
        if (target.exists()) return
        target.parentFile?.mkdirs()
        // Readers must never see a partial copy, or a temporary file removed by the byte-upload worker.
        val temporary = File.createTempFile("upload-cache-", ".part", target.parentFile)
        try {
            DebugLog.i { "STORAGEDBG copy-start ${StorageDiagnostics.state(temporary, source.length())}" }
            source.copyTo(temporary, overwrite = true)
            DebugLog.i { "STORAGEDBG copy-complete ${StorageDiagnostics.state(temporary, source.length())}" }
            if (!temporary.renameTo(target)) {
                DebugLog.w { "STORAGEDBG move-failed ${StorageDiagnostics.state(target, temporary.length())}" }
                throw IOException("Cannot cache uploaded media")
            }
        } finally {
            StorageDiagnostics.delete(temporary, "upload-cache-temporary")
        }
    }

    override fun getLocalFileFor(mxcUrl: String?, fileName: String?, mimeType: String?, isEncrypted: Boolean): File? {
        mxcUrl ?: return null
        // Every bind of a media message asks this, and a timeline scroll binds hundreds — each one a stat
        // on a disk the session database is already hammering, which stalled the main thread for over a
        // second. The answer only changes when something is written or cleared, which bumps [cacheEpoch].
        val key = "$mxcUrl|$fileName|$mimeType|$isEncrypted"
        val epoch = cacheEpoch.get()
        localFileCache[key]?.takeIf { it.epoch == epoch }?.let { return it.file }
        val file = getFiles(mxcUrl, fileName, mimeType, isEncrypted).getClearFile().takeIf { it.exists() }
        localFileCache[key] = LocalFileLookup(epoch, file)
        return file
    }

    private data class LocalFileLookup(val epoch: Long, val file: File?)

    private val localFileCache = ConcurrentHashMap<String, LocalFileLookup>()
    private val cacheEpoch = AtomicLong(0)

    /** Anything that writes or removes a cached file makes every remembered answer suspect. */
    private fun invalidateLocalFileCache() {
        cacheEpoch.incrementAndGet()
        localFileCache.clear()
    }

    override fun isUploadPending(mxcUrl: String?): Boolean {
        mxcUrl ?: return false
        return pendingMediaUploadRegistry.isPending(mxcUrl)
    }

    override fun isFileInCache(
            mxcUrl: String?,
            fileName: String,
            mimeType: String?,
            elementToDecrypt: ElementToDecrypt?
    ): Boolean {
        return fileState(mxcUrl, fileName, mimeType, elementToDecrypt) is FileService.FileState.InCache
    }

    internal data class CachedFiles(
            // This is the downloaded file. Can be clear or encrypted
            val file: File,
            // This is the decrypted file. Null if the original file is not encrypted
            val decryptedFile: File?
    ) {
        fun getClearFile(): File = decryptedFile ?: file
    }

    private fun getFiles(
            mxcUrl: String,
            fileName: String?,
            mimeType: String?,
            isEncrypted: Boolean
    ): CachedFiles {
        val hashFolder = mxcUrl.md5()
        val safeFileName = safeFileName(fileName, mimeType)
        return if (isEncrypted) {
            // Encrypted file
            CachedFiles(
                    File(downloadFolder, "$hashFolder/$ENCRYPTED_FILENAME"),
                    File(decryptedFolder, "$hashFolder/$safeFileName")
            )
        } else {
            // Clear file
            CachedFiles(
                    File(downloadFolder, "$hashFolder/$safeFileName"),
                    null
            )
        }
    }

    override fun fileState(
            mxcUrl: String?,
            fileName: String,
            mimeType: String?,
            elementToDecrypt: ElementToDecrypt?
    ): FileService.FileState {
        mxcUrl ?: return FileService.FileState.Unknown
        val files = getFiles(mxcUrl, fileName, mimeType, elementToDecrypt != null)
        if (files.file.exists()) {
            return FileService.FileState.InCache(
                    decryptedFileInCache = files.getClearFile().exists()
            )
        }
        val isDownloading = synchronized(ongoing) {
            ongoing[mxcUrl] != null
        }
        return if (isDownloading) FileService.FileState.Downloading else FileService.FileState.Unknown
    }

    /**
     * Use this URI and pass it to intent using flag Intent.FLAG_GRANT_READ_URI_PERMISSION
     * (if not other app won't be able to access it).
     */
    override fun getTemporarySharableURI(
            mxcUrl: String?,
            fileName: String,
            mimeType: String?,
            elementToDecrypt: ElementToDecrypt?
    ): String? {
        mxcUrl ?: return null
        // this string could be extracted no?
        val authority = "${context.packageName}.mx-sdk.fileprovider"
        val targetFile = getFiles(mxcUrl, fileName, mimeType, elementToDecrypt != null).getClearFile()
        if (!targetFile.exists()) return null
        return FileProvider.getUriForFile(context, authority, targetFile).toString()
    }

    override fun getCacheSize(): Long {
        return downloadFolder.walkTopDown()
                .onEnter {
                    Timber.v("Get size of ${it.absolutePath}")
                    true
                }
                .sumOf { it.length() }
    }

    override fun clearCache() {
        StorageDiagnostics.delete(downloadFolder, "cache-clear", recursive = true)
        invalidateLocalFileCache()
    }

    override fun clearDecryptedCache() {
        StorageDiagnostics.delete(decryptedFolder, "decrypted-cache-clear", recursive = true)
        invalidateLocalFileCache()
    }

    companion object {
        // Generous, but a stuck download must eventually release its `ongoing` entry.
        private const val DOWNLOAD_TIMEOUT_MS = 30 * 60_000L

        private const val ENCRYPTED_FILENAME = "encrypted.bin"
        private const val SERVER_FILENAME_SIDECAR = ".server_filename"

        // The extension would be added from the mimetype
        const val DEFAULT_FILENAME = "file"
    }
}
