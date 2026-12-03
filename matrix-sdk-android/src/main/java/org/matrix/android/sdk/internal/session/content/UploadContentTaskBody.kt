/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package org.matrix.android.sdk.internal.session.content

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.matrix.android.sdk.api.debug.DebugLog
import org.matrix.android.sdk.api.extensions.tryOrNull
import org.matrix.android.sdk.api.listeners.ProgressListener
import org.matrix.android.sdk.api.session.content.ContentAttachmentData
import org.matrix.android.sdk.api.session.crypto.model.EncryptedFileInfo
import org.matrix.android.sdk.api.session.events.model.Content
import org.matrix.android.sdk.api.session.events.model.toContent
import org.matrix.android.sdk.api.session.events.model.toModel
import org.matrix.android.sdk.api.session.room.model.message.AudioWaveformInfo
import org.matrix.android.sdk.api.session.room.model.message.MessageAudioContent
import org.matrix.android.sdk.api.session.room.model.message.MessageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageFileContent
import org.matrix.android.sdk.api.session.room.model.message.MessageGalleryContent
import org.matrix.android.sdk.api.session.room.model.message.MessageImageContent
import org.matrix.android.sdk.api.session.room.model.message.MessageStickerContent
import org.matrix.android.sdk.api.session.room.model.message.MessageVideoContent
import org.matrix.android.sdk.api.session.room.model.message.ThumbnailInfo
import org.matrix.android.sdk.api.session.room.model.message.coerceGalleryJsonNumbers
import org.matrix.android.sdk.api.session.room.model.message.galleryFallbackBody
import org.matrix.android.sdk.api.session.room.model.message.toAttachmentContent
import org.matrix.android.sdk.api.session.room.model.message.toAttachmentContents
import org.matrix.android.sdk.api.session.room.model.message.toGalleryItem
import org.matrix.android.sdk.api.session.room.send.SendState
import org.matrix.android.sdk.api.settings.LightweightSettingsStorage
import org.matrix.android.sdk.api.util.JsonDict
import org.matrix.android.sdk.api.util.MimeTypes
import org.matrix.android.sdk.internal.crypto.attachments.MXEncryptedAttachments
import org.matrix.android.sdk.internal.database.mapper.ContentMapper
import org.matrix.android.sdk.internal.database.mapper.asDomain
import org.matrix.android.sdk.internal.network.ProgressRequestBody
import org.matrix.android.sdk.internal.platform.BackgroundQueuePolicy
import org.matrix.android.sdk.internal.platform.BackgroundTaskScheduler
import org.matrix.android.sdk.internal.platform.BackgroundTaskType
import org.matrix.android.sdk.internal.platform.backgroundTask
import org.matrix.android.sdk.internal.session.room.send.CancelSendTracker
import org.matrix.android.sdk.internal.session.room.send.LocalEchoRepository
import org.matrix.android.sdk.internal.session.room.send.MultipleEventSendingDispatcherWorkerParams
import org.matrix.android.sdk.internal.session.room.send.SkipCompressionTracker
import org.matrix.android.sdk.internal.session.room.send.uploadWorkTag
import org.matrix.android.sdk.internal.util.TemporaryFileCreator
import org.matrix.android.sdk.internal.util.time.Clock
import org.matrix.android.sdk.internal.util.toMatrixErrorStr
import org.matrix.android.sdk.internal.worker.BackgroundTaskBody
import org.matrix.android.sdk.internal.worker.BackgroundTaskContext
import org.matrix.android.sdk.internal.worker.BackgroundTaskOutcome
import timber.log.Timber
import java.io.File
import javax.inject.Inject

/** A content URI reserved through MSC2246 whose bytes still have to be sent. */
private data class DeferredUpload(
        val contentUri: String,
        val filename: String?,
        val mimeType: String?,
        val isEncrypted: Boolean,
        val clearFilePath: String,
        val encryptedFilePath: String?,
)

private data class NewAttachmentAttributes(
        val newWidth: Int? = null,
        val newHeight: Int? = null,
        val newFileSize: Long,
        val newMimeType: String? = null,
        val newIsAnimated: Boolean? = null,
)

private data class PreparedMediaEcho(val originalContent: String?, val preparedContent: String?)

/**
 * Possible previous worker: None.
 * Possible next worker    : Always [MultipleEventSendingDispatcherWorker].
 */
private typealias Params = UploadContentWorkerParams

internal class UploadContentTaskBody @Inject constructor(
        private val fileUploader: FileUploader,
        private val contentUploadStateTracker: DefaultContentUploadStateTracker,
        private val fileService: UploadedMediaCache,
        private val cancelSendTracker: CancelSendTracker,
        private val skipCompressionTracker: SkipCompressionTracker,
        private val media: AttachmentMediaProcessor,
        private val imageExitTagRemover: ImageExifTagRemover,
        private val lightweightSettingsStorage: LightweightSettingsStorage,
        private val thumbnailExtractor: ThumbnailExtractor,
        private val localEchoRepository: LocalEchoRepository,
        private val temporaryFileCreator: TemporaryFileCreator,
        private val clock: Clock,
        private val backgroundTaskScheduler: BackgroundTaskScheduler,
        private val pendingMediaUploadRegistry: PendingMediaUploadRegistry,
        private val failedMediaUploadRecovery: FailedMediaUploadRecovery,
) : BackgroundTaskBody<UploadContentWorkerParams> {

    override suspend fun execute(params: Params, context: BackgroundTaskContext): BackgroundTaskOutcome {
        Timber.v("Starting upload media work with params $params")
        // Just defensive code to ensure that we never have an uncaught exception that could break the queue
        return try {
            internalDoWork(params, context)
        } catch (failure: Throwable) {
            Timber.e(failure)
            handleFailure(params, failure)
        }
    }

    /**
     * The user asked for this send to go away — as opposed to [BackgroundTaskContext.isStopped], which only means the scheduler
     * took the task away (lost constraint, doze, system pressure) and will run it again.
     */
    private fun isCancelledByUser(params: Params): Boolean =
            params.localEchoIds.all { cancelSendTracker.isCancelRequestedFor(it.eventId, it.roomId) }

    private suspend fun internalDoWork(params: Params, context: BackgroundTaskContext): BackgroundTaskOutcome {
        // Failing kills the chain for good and strands the echo at "Waiting…" with nothing to retry it,
        // so only a real cancel may do that; a system stop has to come back as a retry.
        if (context.isStopped && !isCancelledByUser(params)) return BackgroundTaskOutcome.Retry
        if (isCancelledByUser(params)) {
            Timber.e("## Send: Work cancelled by user")
            media.releaseSource(params.attachment)
            return BackgroundTaskOutcome.Failure
        }

        if (params.galleryItemIndex != null && isGalleryAlreadyFailed(params)) {
            // An earlier item of the same gallery failed; don't waste the upload, fail the event.
            return handleFailure(params, Throwable("An earlier item of this gallery failed to upload"))
        }

        val attachment = params.attachment
        val filesToDelete = hashSetOf<File>()
        // Candidates to hand to UploadMediaBytesWorker, which deletes them once uploaded and cached.
        // Only spared below once that worker is actually queued, so a failure in between can't strand them.
        val filesToKeep = hashSetOf<File>()
        var handedOver = false
        val preparedEchoes = mutableMapOf<String, PreparedMediaEcho>()

        return try {
            // Materialize the source to a local temp file. Deferred until first access so the
            // video+compress happy path (which feeds the source URI straight into Media3) never
            // pays the cost of copying a multi-hundred-MB file.
            var cachedWorkingFile: File? = null
            suspend fun workingFile(): File {
                cachedWorkingFile?.let { return it }
                val f = temporaryFileCreator.create().also { filesToDelete.add(it) }
                media.openSource(attachment).use { inStream -> f.outputStream().use { inStream.copyTo(it) } }
                cachedWorkingFile = f
                return f
            }

            val progressListener = object : ProgressRequestBody.Listener {
                override val logContext get() = "file transfers=${params.localEchoIds.map { it.eventId.hashCode().toString(16) }} item=${params.galleryItemIndex}"

                override fun onStart(isRetry: Boolean) {
                    if (context.isStopped) return
                    notifyTracker(params) {
                        contentUploadStateTracker.setUploadStarted(
                                it, isRetry || context.attemptCount > 0,
                                itemIndex = params.galleryItemIndex, sizes = params.galleryItemSizes,
                        )
                    }
                }

                override fun onComplete() {
                    if (context.isStopped) return
                    notifyTracker(params) {
                        contentUploadStateTracker.setUploadAwaitingResponse(it, itemIndex = params.galleryItemIndex, sizes = params.galleryItemSizes)
                    }
                }

                override fun onProgress(current: Long, total: Long) {
                    if (context.isStopped) return
                    notifyItemPhase(params, current, total) { contentUploadStateTracker.setProgress(it, current, total) }
                }
            }

            var uploadedFileEncryptedFileInfo: EncryptedFileInfo? = null

            try {
                val fileToUpload: File
                var transcodedVideoFile: File? = null
                var waveformDeferred: Deferred<List<Int>?>? = null
                // Display dims: a file uploaded untouched keeps its EXIF rotation, so what the
                // recipient sees is the rotated shape, not the one stored in the pixels.
                var newAttachmentAttributes = NewAttachmentAttributes(
                        params.attachment.displayWidth?.toInt(),
                        params.attachment.displayHeight?.toInt(),
                        params.attachment.size
                )

                // The room this is going to may have its own answer; the account's is the default.
                val stripMetadata = attachment.stripMetadata ?: lightweightSettingsStorage.shouldStripMediaMetadata()

                // SVGs must bypass pixel compression and EXIF processing, which discard their dimensions.
                val isVector = attachment.getSafeMimeType() == MimeTypes.Svg
                // Anything the sender chose is honoured even at "original size", which only means
                // "don't apply the automatic downscale".
                // "Original size" is chosen per attachment, so it overrides the send's own answer.
                val compressThisOne = (params.compressBeforeSending || attachment.hasCustomCompression) &&
                        !(attachment.keepOriginalSize && !attachment.hasCustomCompression) &&
                        !skipCompressionTracker.isRequested(params.echoEventIds()) &&
                        !(attachment.type == ContentAttachmentData.Type.IMAGE && isVector) &&
                        !lightweightSettingsStorage.isBelowCompressionThreshold(attachment, ::workingFile)
                val compressedImage = if (attachment.type == ContentAttachmentData.Type.IMAGE && compressThisOne) {
                    notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setCompressingImage(it) }
                    val working = workingFile()
                    unlessCompressionSkipped(params) { media.compressImage(working, attachment) }
                } else {
                    null
                }
                val videoOutcome = if (attachment.type == ContentAttachmentData.Type.VIDEO && compressThisOne) {
                    unlessCompressionSkipped(params) { compressVideo(params, newAttachmentAttributes, filesToDelete, ::workingFile, stripMetadata) }
                } else {
                    null
                }
                // A compressed result takes the estimate's place when the echo is pointed at it.
                if (compressedImage == null && videoOutcome?.transcodedFile == null && attachment.hasCompressionEstimate) {
                    params.localEchoIds.forEach { clearCompressionEstimate(it.eventId) }
                }
                if (compressedImage != null) {
                    val working = workingFile()
                    val compressed = compressedImage.let { result ->
                        // Bytes that came back untouched still carry what a re-encode would have dropped.
                        if (result.file != working || !stripMetadata) {
                            result
                        } else {
                            imageExitTagRemover.stripImageMetadata(working)?.let { CompressedImage(it, result.mimeType) }
                                    ?: media.reEncodeImageStrippingMetadata(working)
                        }
                    }
                    fileToUpload = compressed.file.also { filesToDelete.add(it) }
                    newAttachmentAttributes = measureImageAttributes(fileToUpload, compressed.mimeType)
                } else if (videoOutcome != null) {
                    fileToUpload = videoOutcome.fileToUpload
                    newAttachmentAttributes = videoOutcome.attributes
                    transcodedVideoFile = videoOutcome.transcodedFile
                } else if (attachment.type == ContentAttachmentData.Type.IMAGE && !isVector) {
                    // Original-size image: strip metadata in place when possible, otherwise re-encode.
                    val working = workingFile()
                    val stripped = if (stripMetadata) imageExitTagRemover.stripImageMetadata(working) else working
                    if (stripped != null) {
                        fileToUpload = stripped.also { if (it !== working) filesToDelete.add(it) }
                        newAttachmentAttributes = newAttachmentAttributes.copy(newFileSize = fileToUpload.length())
                    } else {
                        // Format can't be scrubbed in place (e.g. HEIC) — re-encode so nothing leaks.
                        notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setCompressingImage(it) }
                        val reEncoded = media.reEncodeImageStrippingMetadata(working)
                        fileToUpload = reEncoded.file.also { if (it !== working) filesToDelete.add(it) }
                        newAttachmentAttributes = if (reEncoded.mimeType != null) {
                            measureImageAttributes(fileToUpload, reEncoded.mimeType)
                        } else {
                            newAttachmentAttributes.copy(newFileSize = fileToUpload.length())
                        }
                    }
                } else {
                    // A JPEG/PNG/WebP shared through the file/document picker lands here rather than the
                    // IMAGE branch; scrub it too so "send as file" doesn't leak EXIF. Videos sent at
                    // original size are re-muxed to drop their location/metadata atoms.
                    val strippedVideo = if (stripMetadata && attachment.type == ContentAttachmentData.Type.VIDEO) {
                        // Re-mux from the source URI so the video is read once, not copied to a working
                        // file and then read again — two full passes over a large file before it can send.
                        notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setProcessingVideo(it, 0f) }
                        val stripProgress = object : ProgressListener {
                            // Only notify on whole-percent changes: the muxer reports every packet,
                            // and each report posts a main-thread runnable.
                            private var lastPercent = -1
                            override fun onProgress(progress: Int, total: Int) {
                                val percent = if (total > 0) progress * 100 / total else 0
                                if (percent == lastPercent) return
                                lastPercent = percent
                                notifyItemPhase(params, 0L, 0L) {
                                    contentUploadStateTracker.setProcessingVideo(it, percent / 100f)
                                }
                            }
                        }
                        media.stripVideoMetadata(attachment, stripProgress)
                                ?.also { filesToDelete.add(it) }
                    } else {
                        null
                    }
                    val working = strippedVideo ?: workingFile()
                    fileToUpload = when {
                        strippedVideo != null -> working.also {
                            newAttachmentAttributes = newAttachmentAttributes.copy(newFileSize = it.length())
                        }
                        !stripMetadata -> working
                        attachment.type == ContentAttachmentData.Type.AUDIO ||
                                attachment.type == ContentAttachmentData.Type.VOICE_MESSAGE -> {
                            // Sound carries a title, an artist and its cover art as well as where it
                            // was recorded; only the last of those is worth taking off it.
                            media.stripAudioMetadataInPlace(working)
                            working
                        }
                        attachment.type == ContentAttachmentData.Type.FILE ->
                            (imageExitTagRemover.stripImageMetadata(working) ?: working).also { scrubbed ->
                                if (scrubbed !== working) {
                                    filesToDelete.add(scrubbed)
                                    newAttachmentAttributes = newAttachmentAttributes.copy(newFileSize = scrubbed.length())
                                }
                            }
                        attachment.type == ContentAttachmentData.Type.VIDEO ->
                            (media.stripVideoMetadata(working) ?: working).also { stripped ->
                                if (stripped !== working) {
                                    filesToDelete.add(stripped)
                                    newAttachmentAttributes = newAttachmentAttributes.copy(newFileSize = stripped.length())
                                }
                            }
                        else -> working
                    }
                    if (attachment.type == ContentAttachmentData.Type.VIDEO) {
                        // The echo's videoInfo was measured against the decoded frame (display
                        // orientation); the picker metadata can be orientation-blind, so don't
                        // overwrite the echo's dims when sending the original file.
                        newAttachmentAttributes = newAttachmentAttributes.copy(newWidth = null, newHeight = null)
                    }
                    val storedWaveform = attachment.waveform
                    val needsWaveform = attachment.type == ContentAttachmentData.Type.VOICE_MESSAGE &&
                            (storedWaveform.isNullOrEmpty() || storedWaveform.all { it == 0 })
                    if (needsWaveform) {
                        notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setProcessingAudio(it) }
                        // Reading the peaks decodes the whole file, which the upload has no need to
                        // wait behind: the two run together and the answer is collected when the
                        // event is written. A child of this job, so cancelling the send stops it.
                        val waveformSource = fileToUpload
                        waveformDeferred = CoroutineScope(currentCoroutineContext()).async(Dispatchers.IO) {
                            tryOrNull("## Failed to read the voice message waveform") {
                                media.extractWaveform(waveformSource).takeIf { it.isNotEmpty() }
                            }
                        }
                    }
                    // Fix: OpenableColumns.SIZE may return -1 or 0
                    if (params.attachment.size <= 0) {
                        newAttachmentAttributes = newAttachmentAttributes.copy(newFileSize = fileToUpload.length())
                    }
                }

                // MSC4230: sniff the bytes we are actually about to upload, so a compression pass that
                // flattened or re-encoded the animation is reflected rather than the original's format.
                if (attachment.type == ContentAttachmentData.Type.IMAGE) {
                    val format = sniffImageFormat(fileToUpload)
                    newAttachmentAttributes = newAttachmentAttributes.copy(
                            newIsAnimated = format.isAnimated() ?: media.isAnimatedJxl(fileToUpload)
                    )
                }

                DebugLog.i {
                    "UPLOADPREVIEW prepared events=${params.localEchoIds.map { it.eventId }} type=${attachment.type} " +
                            "source=${attachment.displayWidth}x${attachment.displayHeight} requested=${attachment.compressionWidth}x${attachment.compressionHeight} " +
                            "actual=${newAttachmentAttributes.newWidth}x${newAttachmentAttributes.newHeight} fpsLimit=${attachment.compressionFrameRate} bytes=${fileToUpload.length()} " +
                            "file=${fileToUpload.path} transcoded=${transcodedVideoFile != null}"
                }

                // Compression can take a long time; re-check cancellation here so a cancel that
                // arrived mid-compress short-circuits the chain (failure stops the dispatcher
                // from then trying to send the half-baked event with a local file:// URL).
                if (context.isStopped && !isCancelledByUser(params)) return BackgroundTaskOutcome.Retry
                if (isCancelledByUser(params)) {
                    notifyTracker(params) { contentUploadStateTracker.setFailure(it, Throwable("Cancelled")) }
                    return BackgroundTaskOutcome.Failure
                }

                if (transcodedVideoFile != null || compressedImage != null) {
                    val localUrl = Uri.fromFile(fileToUpload).toString()
                    val localThumbnail = if (attachment.type == ContentAttachmentData.Type.VIDEO) {
                        UploadThumbnailResult(
                                localUrl, null,
                                newAttachmentAttributes.newWidth ?: 0, newAttachmentAttributes.newHeight ?: 0,
                                fileToUpload.length(), null, newAttachmentAttributes.newMimeType ?: MimeTypes.Mp4,
                        )
                    } else null
                    params.localEchoIds.forEach {
                        updateEvent(it.eventId, localUrl, null, localThumbnail, null, null,
                                newAttachmentAttributes, params.galleryItemIndex, preparedEchoes)
                    }
                }

                val encryptedFile: File?
                if (params.isEncrypted) {
                    Timber.v("## Encrypt file")
                    encryptedFile = temporaryFileCreator.create()
                            .also { filesToDelete.add(it) }

                    uploadedFileEncryptedFileInfo =
                            MXEncryptedAttachments.encrypt(fileToUpload.inputStream(), encryptedFile, clock) { read, total ->
                                notifyItemPhase(params, 0L, 0L) {
                                    contentUploadStateTracker.setEncrypting(it, read.toLong(), total.toLong())
                                }
                            }
                } else {
                    encryptedFile = null
                }

                val uploadFilename = if (params.isEncrypted) null else renameForMime(attachment.name, newAttachmentAttributes.newMimeType)
                val uploadMimeType = if (params.isEncrypted) {
                    MimeTypes.OctetStream
                } else {
                    newAttachmentAttributes.newMimeType ?: attachment.getSafeMimeType()
                }
                val bytesToUpload = encryptedFile ?: fileToUpload

                // Reserving skips uploadFile's size guard, and a file the server will refuse must fail
                // before the event goes out rather than after.
                fileUploader.checkUploadSize(bytesToUpload)

                // MSC2246: reserving the content URI first lets the event be sent straight away, with the
                // bytes following on their own queue. Null means the server can't (or won't right now), so
                // fall back to uploading the bytes and only then sending.
                val reserved = tryOrNull("## Failed to reserve a content URI") { fileUploader.createMedia() }
                val contentUri = if (reserved != null) {
                    reserved.contentUri
                } else {
                    Timber.v("## Uploading file synchronously")
                    fileUploader.uploadFile(
                            file = bytesToUpload,
                            filename = uploadFilename,
                            mimeType = uploadMimeType,
                            progressListener = progressListener
                    ).contentUri
                }

                val cacheFilename = renameForMime(params.attachment.name, newAttachmentAttributes.newMimeType)
                val cacheMimeType = newAttachmentAttributes.newMimeType ?: params.attachment.getSafeMimeType()

                if (reserved == null) {
                    Timber.v("## Update cache storage for $contentUri")
                    try {
                        fileService.storeDataFor(
                                mxcUrl = contentUri,
                                filename = cacheFilename,
                                mimeType = cacheMimeType,
                                // Cache the bytes we actually uploaded, not the original — otherwise the
                                // sender's timeline serves the pre-compression file from cache while
                                // remote clients download the compressed one.
                                originalFile = fileToUpload,
                                encryptedFile = encryptedFile
                        )
                    } catch (failure: Throwable) {
                        Timber.e(failure, "## Failed to update file cache")
                    }
                } else {
                    // Caching means copying the whole file, so it waits until after the event has gone
                    // out; UploadMediaBytesWorker does it, and owns these files from here on.
                    filesToKeep.add(fileToUpload)
                    encryptedFile?.let { filesToKeep.add(it) }
                    // Point the sender's own timeline at the local bytes until the upload lands: the
                    // homeserver has nothing to serve for this URI yet. Always the plaintext, which is
                    // what both the renderer and the file cache want.
                    pendingMediaUploadRegistry.markPending(
                            contentUri = contentUri,
                            localFile = fileToUpload,
                            ownedFiles = listOfNotNull(encryptedFile),
                            eventIds = params.localEchoIds.map { it.eventId }.toSet(),
                    )
                }

                val uploadThumbnailResult = dealWithThumbnail(params, transcodedVideoFile, context)
                val imageBlurHash = if (attachment.type == ContentAttachmentData.Type.IMAGE) {
                    media.encodeBlurHash(fileToUpload)
                } else {
                    null
                }

                handleSuccess(
                        params,
                        contentUri,
                        uploadedFileEncryptedFileInfo,
                        uploadThumbnailResult,
                        imageBlurHash,
                        waveformDeferred?.await(),
                        newAttachmentAttributes,
                        deferredUpload = reserved?.let {
                            DeferredUpload(
                                    contentUri = contentUri,
                                    filename = cacheFilename,
                                    mimeType = cacheMimeType,
                                    isEncrypted = params.isEncrypted,
                                    clearFilePath = fileToUpload.absolutePath,
                                    encryptedFilePath = encryptedFile?.absolutePath,
                            )
                        },
                        onHandedOver = { handedOver = it },
                        context = context,
                ).also { preparedEchoes.clear() }
            } catch (t: Throwable) {
                Timber.e(t, "## ERROR ${t.localizedMessage}")
                handleFailure(params, t)
            }
        } catch (e: Exception) {
            Timber.e(e, "## ERROR")
            handleFailure(params, e)
        } finally {
            // Failed/cancelled uploads must not leave an echo pointing at a temporary compressed file.
            withContext(NonCancellable) {
                preparedEchoes.forEach { (eventId, content) ->
                    try {
                        localEchoRepository.updateEcho(eventId) { event ->
                            val current = ContentMapper.map(event.content, castJsonNumbers = true)
                            val restored = restorePreparedMediaEcho(current, ContentMapper.map(content.originalContent, castJsonNumbers = true),
                                    ContentMapper.map(content.preparedContent, castJsonNumbers = true), params.galleryItemIndex)
                            if (restored != current) {
                                event.content = ContentMapper.map(restored)
                                DebugLog.i { "UPLOADPREVIEW prepared echo restored event=$eventId" }
                            }
                        }
                    } catch (failure: Throwable) {
                        Timber.w(failure, "Failed to restore prepared media echo")
                    }
                }
            }
            // Delete all temporary files
            (if (handedOver) filesToDelete - filesToKeep else filesToDelete).forEach {
                tryOrNull { it.delete() }
            }
        }
    }

    private fun Params.echoEventIds() = localEchoIds.map { it.eventId }

    private suspend fun clearCompressionEstimate(eventId: String) {
        localEchoRepository.updateEcho(eventId) { event ->
            val content = ContentMapper.map(event.content, castJsonNumbers = true) ?: return@updateEcho
            event.content = ContentMapper.map(withoutCompressionEstimate(content))
        }
    }

    private val ContentAttachmentData.hasCompressionEstimate get() = estimatedSize != null || estimatedWidth != null

    /** Runs [compression], or returns null once the sender asks to send the original instead. */
    private suspend fun <T> unlessCompressionSkipped(params: Params, compression: suspend () -> T): T? = coroutineScope {
        val eventIds = params.echoEventIds()
        val work = async { compression() }
        val watcher = launch {
            skipCompressionTracker.awaitRequest(eventIds)
            work.cancel()
        }
        try {
            work.await()
        } catch (failure: CancellationException) {
            if (!isActive) throw failure
            DebugLog.i { "UPLOADDBG transfers=${eventIds.map { it.hashCode().toString(16) }} compression skipped" }
            null
        } finally {
            watcher.cancel()
        }
    }

    private data class VideoCompressOutcome(
            val fileToUpload: File,
            val attributes: NewAttachmentAttributes,
            val transcodedFile: File?,
    )

    private suspend fun compressVideo(
            params: Params,
            initialAttributes: NewAttachmentAttributes,
            filesToDelete: HashSet<File>,
            fallbackToWorkingFile: suspend () -> File,
            stripMetadata: Boolean,
    ): VideoCompressOutcome {
        val progressListener = object : ProgressListener {
            override fun onProgress(progress: Int, total: Int) {
                notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setCompressingVideo(it, progress.toFloat()) }
            }
        }
        val attachment = params.attachment
        val result = media.compressVideo(
                attachment,
                targetWidth = attachment.compressionWidth,
                targetHeight = attachment.compressionHeight,
                targetBitrate = attachment.uploadVideoBitrate,
                progressListener = progressListener,
        )
        return when (result) {
            is VideoCompressionResult.Success -> {
                // Transcoding produces a fresh container with no source metadata atoms.
                val compressedFile = result.compressedFile.also { filesToDelete.add(it) }
                val (w, h) = media.readVideoSize(compressedFile)
                DebugLog.i { "UPLOADPREVIEW video compressed actual=${w}x$h bytes=${compressedFile.length()} file=${compressedFile.path}" }
                VideoCompressOutcome(
                        fileToUpload = compressedFile,
                        attributes = initialAttributes.copy(
                                newFileSize = compressedFile.length(),
                                newWidth = w ?: initialAttributes.newWidth,
                                newHeight = h ?: initialAttributes.newHeight,
                                // The muxer only writes MP4, whatever container came in.
                                newMimeType = MimeTypes.Mp4,
                        ),
                        transcodedFile = compressedFile,
                )
            }
            VideoCompressionResult.CompressionNotNeeded,
            VideoCompressionResult.CompressionCancelled ->
                originalVideoOutcome(fallbackToWorkingFile(), initialAttributes, filesToDelete, stripMetadata)
            is VideoCompressionResult.CompressionFailed -> {
                Timber.e(result.failure, "Video compression failed")
                originalVideoOutcome(fallbackToWorkingFile(), initialAttributes, filesToDelete, stripMetadata)
            }
        }
    }

    // Compression was skipped/failed, so the untouched original would otherwise carry its metadata
    // atoms — re-mux to drop them when stripping is enabled.
    private suspend fun originalVideoOutcome(
            working: File,
            attributes: NewAttachmentAttributes,
            filesToDelete: HashSet<File>,
            stripMetadata: Boolean,
    ): VideoCompressOutcome {
        val file = if (stripMetadata) {
            media.stripVideoMetadata(working)?.also { filesToDelete.add(it) } ?: working
        } else {
            working
        }
        // Stripping re-muxes through the same MP4-only muxer, so the container may have changed.
        val attrs = if (file !== working) attributes.copy(newFileSize = file.length(), newMimeType = MimeTypes.Mp4) else attributes
        return VideoCompressOutcome(file, attrs, transcodedFile = null)
    }

    private fun measureImageAttributes(file: File, mimeType: String?): NewAttachmentAttributes {
        // An undecodable image measures as 0x0 rather than publishing the previous dimensions.
        val measured = media.readImageSize(file)
        return NewAttachmentAttributes(
                newWidth = measured?.first ?: 0,
                newHeight = measured?.second ?: 0,
                newFileSize = file.length(),
                newMimeType = mimeType,
        )
    }

    private data class UploadThumbnailResult(
            val uploadedThumbnailUrl: String,
            val uploadedThumbnailEncryptedFileInfo: EncryptedFileInfo?,
            val width: Int,
            val height: Int,
            val size: Long,
            val blurHash: String?,
            val mimeType: String,
    )

    private suspend fun dealWithThumbnail(params: Params, transcodedVideo: File?, context: BackgroundTaskContext): UploadThumbnailResult? {
        // Frame decode + JPEG encode take seconds on a large video; without a state of their own the
        // progress UI sits on the last processing percent looking hung.
        if (params.attachment.type == ContentAttachmentData.Type.VIDEO) {
            notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setPreparingThumbnail(it) }
        }
        // Prefer the post-transcode file so the thumbnail aspect ratio matches what the player
        // will actually show; otherwise the bubble placeholder ends up the wrong shape.
        val thumbnailData = transcodedVideo?.let { thumbnailExtractor.extractVideoThumbnailFromFile(it) }
                ?: thumbnailExtractor.extractThumbnail(params.attachment)
                ?: return null
        DebugLog.i {
            "UPLOADPREVIEW thumbnail events=${params.localEchoIds.map { it.eventId }} transcoded=${transcodedVideo != null} " +
                    "actual=${thumbnailData.width}x${thumbnailData.height} mime=${thumbnailData.mimeType} bytes=${thumbnailData.size}"
        }
        val thumbnailProgressListener = object : ProgressRequestBody.Listener {
            override val logContext get() = "thumbnail transfers=${params.localEchoIds.map { it.eventId.hashCode().toString(16) }} item=${params.galleryItemIndex}"

            override fun onStart(isRetry: Boolean) {
                if (context.isStopped) return
                notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setUploadStarted(it, isRetry, thumbnail = true) }
            }

            override fun onComplete() {
                if (context.isStopped) return
                notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setUploadAwaitingResponse(it, thumbnail = true) }
            }

            override fun onProgress(current: Long, total: Long) {
                if (context.isStopped) return
                notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setProgressThumbnail(it, current, total) }
            }
        }
        return try {
            if (params.isEncrypted) {
                Timber.v("Encrypt thumbnail")
                notifyItemPhase(params, 0L, 0L) { contentUploadStateTracker.setEncryptingThumbnail(it) }
                val encryptionResult = MXEncryptedAttachments.encryptAttachment(thumbnailData.bytes.inputStream(), clock)
                val contentUploadResponse = fileUploader.uploadByteArray(
                        byteArray = encryptionResult.encryptedByteArray,
                        filename = null,
                        mimeType = MimeTypes.OctetStream,
                        progressListener = thumbnailProgressListener
                )
                UploadThumbnailResult(
                        uploadedThumbnailUrl = contentUploadResponse.contentUri,
                        uploadedThumbnailEncryptedFileInfo = encryptionResult.encryptedFileInfo,
                        width = thumbnailData.width,
                        height = thumbnailData.height,
                        size = thumbnailData.size,
                        blurHash = thumbnailData.blurHash,
                        mimeType = thumbnailData.mimeType,
                )
            } else {
                val contentUploadResponse = fileUploader.uploadByteArray(
                        byteArray = thumbnailData.bytes,
                        filename = "thumb_${params.attachment.name}",
                        mimeType = thumbnailData.mimeType,
                        progressListener = thumbnailProgressListener
                )
                UploadThumbnailResult(
                        uploadedThumbnailUrl = contentUploadResponse.contentUri,
                        uploadedThumbnailEncryptedFileInfo = null,
                        width = thumbnailData.width,
                        height = thumbnailData.height,
                        size = thumbnailData.size,
                        blurHash = thumbnailData.blurHash,
                        mimeType = thumbnailData.mimeType,
                )
            }
        } catch (t: Throwable) {
            Timber.e(t, "Thumbnail upload failed")
            null
        }.also { result ->
            DebugLog.i { "UPLOADPREVIEW thumbnail uploaded url=${result?.uploadedThumbnailUrl} size=${result?.width}x${result?.height}" }
        }
    }

    private suspend fun isGalleryAlreadyFailed(params: Params): Boolean {
        return params.localEchoIds.any {
            localEchoRepository.getUpToDateEcho(it.eventId)?.sendState == SendState.UNDELIVERED
        }
    }

    private fun handleFailure(params: Params, failure: Throwable): BackgroundTaskOutcome {
        notifyTracker(params) { contentUploadStateTracker.setFailure(it, failure) }
        if (params.galleryItemIndex != null) {
            // Later items of the gallery and the dispatcher check this state to short-circuit.
            params.localEchoIds.forEach {
                localEchoRepository.updateSendState(it.eventId, it.roomId, SendState.UNDELIVERED, failure.toMatrixErrorStr())
            }
        }

        return BackgroundTaskOutcome.SuccessWith(params.copy(lastFailureMessage = failure.toMatrixErrorStr()))
    }

    private suspend fun handleSuccess(
            params: Params,
            attachmentUrl: String,
            encryptedFileInfo: EncryptedFileInfo?,
            thumbnail: UploadThumbnailResult?,
            imageBlurHash: String?,
            audioWaveform: List<Int>?,
            newAttachmentAttributes: NewAttachmentAttributes,
            deferredUpload: DeferredUpload?,
            onHandedOver: (Boolean) -> Unit,
            context: BackgroundTaskContext,
    ): BackgroundTaskOutcome {
        params.localEchoIds.forEach {
            updateEvent(
                    it.eventId, attachmentUrl, encryptedFileInfo, thumbnail, imageBlurHash, audioWaveform, newAttachmentAttributes,
                    params.galleryItemIndex,
            )
        }
        // Not before: until the echo points at the uploaded media, playing it reads this file.
        if (params.attachment.type == ContentAttachmentData.Type.VOICE_MESSAGE) {
            media.deleteSource(params.attachment)
        }
        // A deferred upload's bytes are still to come; UploadMediaBytesWorker settles that item.
        if (deferredUpload == null) {
            notifyItemSettled(params)
        }

        deferredUpload?.let { onHandedOver(enqueueByteUpload(params, it)) }

        val sendParams = MultipleEventSendingDispatcherWorkerParams(
                sessionId = params.sessionId,
                localEchoIds = params.localEchoIds,
                isEncrypted = params.isEncrypted,
                sendAfterEventIds = params.sendAfterEventIds,
        )
        return BackgroundTaskOutcome.SuccessWith(sendParams).also {
            Timber.v("## handleSuccess $attachmentUrl, work is stopped ${context.isStopped}")
            media.releaseSource(params.attachment)
            failedMediaUploadRecovery.discardPreserved(params.attachment.queryUri)
        }
    }

    /** Queued separately from the send chain so the event goes out immediately. */
    private fun enqueueByteUpload(params: Params, deferred: DeferredUpload): Boolean {
        if (params.localEchoIds.isEmpty()) return false
        backgroundTaskScheduler.enqueueUnique(
                UploadMediaBytesWorkerParams.workName(params.sessionId, deferred.contentUri),
                BackgroundQueuePolicy.REPLACE,
                backgroundTask(
                        type = BackgroundTaskType.UPLOAD_MEDIA_BYTES,
                        params = UploadMediaBytesWorkerParams(
                                sessionId = params.sessionId,
                                localEchoIds = params.localEchoIds,
                                contentUri = deferred.contentUri,
                                filename = deferred.filename,
                                mimeType = deferred.mimeType,
                                isEncrypted = deferred.isEncrypted,
                                clearFilePath = deferred.clearFilePath,
                                encryptedFilePath = deferred.encryptedFilePath,
                                galleryItemIndex = params.galleryItemIndex,
                                galleryItemSizes = params.galleryItemSizes,
                        ),
                        matrixConstraints = true,
                        isolateInput = true,
                        extraTags = params.localEchoIds.map { uploadWorkTag(it.eventId) },
                )
        )
        return true
    }

    private suspend fun updateEvent(
            eventId: String,
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            thumbnail: UploadThumbnailResult?,
            imageBlurHash: String?,
            audioWaveform: List<Int>?,
            newAttachmentAttributes: NewAttachmentAttributes,
            galleryItemIndex: Int? = null,
            preparedEchoes: MutableMap<String, PreparedMediaEcho>? = null,
    ) {
        localEchoRepository.updateEcho(eventId) { event ->
            val previousContent = event.content
            val content: Content? = event.asDomain(castJsonNumbers = true).content
            fun Content?.withUploadedMedia(): Content {
                val messageContent: MessageContent? = this.toModel() ?: this.toModel<MessageStickerContent>()
                // Retrieve potential additional content from the original event
                val additionalContent = this.orEmpty() - messageContent?.toContent().orEmpty().keys
                val updatedContent = when (messageContent) {
                    is MessageImageContent -> messageContent.update(url, encryptedFileInfo, imageBlurHash, newAttachmentAttributes)
                    is MessageVideoContent -> messageContent.update(url, encryptedFileInfo, thumbnail, newAttachmentAttributes)
                    is MessageFileContent -> messageContent.update(url, encryptedFileInfo, newAttachmentAttributes.newFileSize)
                    is MessageAudioContent -> messageContent.update(url, encryptedFileInfo, newAttachmentAttributes.newFileSize, audioWaveform)
                    is MessageStickerContent -> messageContent.update(url, encryptedFileInfo, imageBlurHash, newAttachmentAttributes)
                    is MessageGalleryContent -> messageContent
                            .updateItem(galleryItemIndex, url, encryptedFileInfo, thumbnail, imageBlurHash, audioWaveform, newAttachmentAttributes)
                    else -> messageContent
                }
                DebugLog.i {
                    "UPLOADPREVIEW echo content event=$eventId gallery=$galleryItemIndex class=${messageContent?.javaClass?.simpleName} " +
                            "url=$url actual=${newAttachmentAttributes.newWidth}x${newAttachmentAttributes.newHeight} " +
                            "thumbnail=${thumbnail?.uploadedThumbnailUrl} size=${thumbnail?.width}x${thumbnail?.height}"
                }
                return updatedContent.toContent().plus(additionalContent)
            }
            // An edit carries the media twice: the copy under m.new_content is the one clients display.
            @Suppress("UNCHECKED_CAST")
            val newContent = (content?.get("m.new_content") as? Content)?.withUploadedMedia()
            val updated = content.withUploadedMedia()
            event.content = ContentMapper.map(if (newContent == null) updated else updated + ("m.new_content" to newContent))
            preparedEchoes?.put(eventId, PreparedMediaEcho(previousContent, event.content))
        }
    }

    private fun MessageGalleryContent.updateItem(
            index: Int?,
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            thumbnail: UploadThumbnailResult?,
            imageBlurHash: String?,
            audioWaveform: List<Int>?,
            newAttachmentAttributes: NewAttachmentAttributes,
    ): MessageGalleryContent {
        if (index == null || index !in itemtypes.indices) return this
        val item = itemtypes[index].toAttachmentContent() ?: return this
        val updatedItem = when (item) {
            is MessageImageContent -> item.update(url, encryptedFileInfo, imageBlurHash, newAttachmentAttributes)
            is MessageVideoContent -> item.update(url, encryptedFileInfo, thumbnail, newAttachmentAttributes)
            is MessageFileContent -> item.update(url, encryptedFileInfo, newAttachmentAttributes.newFileSize)
            is MessageAudioContent -> item.update(url, encryptedFileInfo, newAttachmentAttributes.newFileSize, audioWaveform)
            else -> item
        }
        val newItemDict = updatedItem.toGalleryItem() ?: return this
        // Sibling items are Doubles after the same Any-adapter round trip.
        @Suppress("UNCHECKED_CAST")
        val newItems = itemtypes.toMutableList().apply { set(index, newItemDict) }
                .map { coerceGalleryJsonNumbers(it) as JsonDict }
        // The fallback body mirrors the items, so it follows their urls; a caption never changes.
        val newBody = if (body == galleryFallbackBody(galleryItems())) galleryFallbackBody(newItems.toAttachmentContents()) else body
        return copy(body = newBody, itemtypes = newItems)
    }

    private fun notifyTracker(params: Params, function: (String) -> Unit) {
        params.localEchoIds.forEach { function.invoke(it.eventId) }
    }

    /** A gallery item folds every phase into the one whole-gallery state; anything else uses [fallback]. */
    private fun notifyItemPhase(params: Params, itemCurrent: Long, itemTotal: Long, fallback: (String) -> Unit) {
        val index = params.galleryItemIndex
        val sizes = params.galleryItemSizes
        if (index == null || sizes.isNullOrEmpty() || index !in sizes.indices) {
            notifyTracker(params, fallback)
            return
        }
        notifyTracker(params) { contentUploadStateTracker.setGalleryProgress(it, index, sizes, itemCurrent, itemTotal) }
    }

    /** The whole send is done, unless this is one item of a gallery whose siblings are still going. */
    private fun notifyItemSettled(params: Params) {
        val index = params.galleryItemIndex
        val sizes = params.galleryItemSizes
        if (index == null || sizes == null) {
            notifyTracker(params) { contentUploadStateTracker.setSuccess(it) }
        } else {
            notifyTracker(params) { contentUploadStateTracker.setGalleryItemSettled(it, index, sizes) }
        }
    }

    private fun MessageImageContent.update(
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            blurHash: String?,
            newAttachmentAttributes: NewAttachmentAttributes?
    ): MessageImageContent {
        val newMime = newAttachmentAttributes?.newMimeType
        // When the mime changed (e.g. JPEG -> WebP after compression), swap the extension on
        // whichever field holds the user-visible filename. If `filename` is set, body is the
        // caption and shouldn't be rewritten.
        val rewriteBody = newMime != null && filename == null
        val rewriteFilename = newMime != null && filename != null
        return copy(
                url = if (encryptedFileInfo == null) url else null,
                encryptedFileInfo = encryptedFileInfo?.copy(url = url),
                body = if (rewriteBody) renameForMime(body, newMime) ?: body else body,
                filename = if (rewriteFilename) renameForMime(filename, newMime) else filename,
                info = info?.let { info ->
                    info.copy(
                            width = newAttachmentAttributes?.newWidth ?: info.width,
                            height = newAttachmentAttributes?.newHeight ?: info.height,
                            size = newAttachmentAttributes?.newFileSize ?: info.size,
                            mimeType = newMime ?: info.mimeType,
                            blurHash = blurHash ?: info.blurHash,
                            localPreviewFps = null,
                            localEstimatedSize = null,
                            isAnimatedStable = newAttachmentAttributes?.newIsAnimated ?: info.isAnimatedStable,
                    )
                }
        )
    }

    private fun renameForMime(name: String?, mimeType: String?): String? = MimeTypes.renameForMimeType(name, mimeType)

    // Only reached by an edit which replaces a sticker: stickers are otherwise sent already uploaded.
    private fun MessageStickerContent.update(
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            blurHash: String?,
            newAttachmentAttributes: NewAttachmentAttributes?
    ): MessageStickerContent {
        val newMime = newAttachmentAttributes?.newMimeType
        return copy(
                url = if (encryptedFileInfo == null) url else null,
                encryptedFileInfo = encryptedFileInfo?.copy(url = url),
                body = if (newMime != null && filename == null) renameForMime(body, newMime) ?: body else body,
                filename = if (newMime != null && filename != null) renameForMime(filename, newMime) else filename,
                info = info?.let { info ->
                    info.copy(
                            width = newAttachmentAttributes?.newWidth ?: info.width,
                            height = newAttachmentAttributes?.newHeight ?: info.height,
                            size = newAttachmentAttributes?.newFileSize ?: info.size,
                            mimeType = newMime ?: info.mimeType,
                            blurHash = blurHash ?: info.blurHash,
                            localPreviewFps = null,
                            isAnimatedStable = newAttachmentAttributes?.newIsAnimated ?: info.isAnimatedStable,
                    )
                }
        )
    }

    private fun MessageVideoContent.update(
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            thumbnail: UploadThumbnailResult?,
            newAttachmentAttributes: NewAttachmentAttributes?
    ): MessageVideoContent {
        val thumbnailUrl = thumbnail?.uploadedThumbnailUrl
        val thumbnailEncryptedFileInfo = thumbnail?.uploadedThumbnailEncryptedFileInfo
        val newMime = newAttachmentAttributes?.newMimeType
        return copy(
                url = if (encryptedFileInfo == null) url else null,
                encryptedFileInfo = encryptedFileInfo?.copy(url = url),
                body = if (newMime != null && filename == null) renameForMime(body, newMime) ?: body else body,
                filename = if (newMime != null && filename != null) renameForMime(filename, newMime) else filename,
                videoInfo = videoInfo?.let { videoInfo ->
                    videoInfo.copy(
                            mimeType = newMime ?: videoInfo.mimeType,
                            thumbnailUrl = if (thumbnailEncryptedFileInfo == null) thumbnailUrl else null,
                            thumbnailFile = thumbnailEncryptedFileInfo?.copy(url = thumbnailUrl),
                            width = newAttachmentAttributes?.newWidth ?: videoInfo.width,
                            height = newAttachmentAttributes?.newHeight ?: videoInfo.height,
                            size = newAttachmentAttributes?.newFileSize ?: videoInfo.size,
                            blurHash = thumbnail?.blurHash ?: videoInfo.blurHash,
                            thumbnailInfo = thumbnail?.let {
                                ThumbnailInfo(width = it.width, height = it.height, size = it.size, mimeType = it.mimeType)
                            } ?: videoInfo.thumbnailInfo,
                            localEstimatedSize = null,
                            localEstimatedWidth = null,
                            localEstimatedHeight = null,
                    )
                }
        )
    }

    private fun MessageFileContent.update(
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            size: Long
    ): MessageFileContent {
        return copy(
                url = if (encryptedFileInfo == null) url else null,
                encryptedFileInfo = encryptedFileInfo?.copy(url = url),
                info = info?.copy(size = size)
        )
    }

    private fun MessageAudioContent.update(
            url: String,
            encryptedFileInfo: EncryptedFileInfo?,
            size: Long,
            waveform: List<Int>?,
    ): MessageAudioContent {
        val updatedWaveformInfo = waveform?.let { scaleWaveformToSpec(it) }?.let {
            (audioWaveformInfo ?: AudioWaveformInfo()).copy(waveform = it)
        } ?: audioWaveformInfo
        return copy(
                url = if (encryptedFileInfo == null) url else null,
                encryptedFileInfo = encryptedFileInfo?.copy(url = url),
                audioInfo = audioInfo?.copy(size = size),
                audioWaveformInfo = updatedWaveformInfo,
        )
    }

    // Matrix MSC2516 caps waveform values at 1024; the extractor returns raw 16-bit PCM peaks.
    private fun scaleWaveformToSpec(raw: List<Int>): List<Int> {
        val max = raw.maxOrNull() ?: return raw
        if (max <= 0) return raw
        return raw.map { (it.toLong() * 1024L / max).toInt().coerceIn(0, 1024) }
    }

    companion object {
        internal const val MAX_IMAGE_SIZE = 800

        /**
         * The slider is anchored so that [STANDARD_QUALITY] reproduces exactly what compression did
         * before it existed; below that trades quality for size, above it the other way.
         */
        internal const val STANDARD_QUALITY = 70
        private const val MIN_IMAGE_QUALITY = 40
        private const val STANDARD_IMAGE_QUALITY = 80
        private const val MIN_VIDEO_BITRATE = 200_000
        private const val STANDARD_VIDEO_BITRATE = 2_000_000
        private const val MAX_VIDEO_BITRATE = 8_000_000

        internal fun imageQualityFor(quality: Int) =
                anchoredScale(quality, MIN_IMAGE_QUALITY, STANDARD_IMAGE_QUALITY, 100)

        internal fun videoBitrateFor(quality: Int) =
                anchoredScale(quality, MIN_VIDEO_BITRATE, STANDARD_VIDEO_BITRATE, MAX_VIDEO_BITRATE)

        private fun anchoredScale(quality: Int, low: Int, standard: Int, high: Int): Int {
            val clamped = quality.coerceIn(0, 100)
            return if (clamped <= STANDARD_QUALITY) {
                low + (standard - low) * clamped / STANDARD_QUALITY
            } else {
                standard + (high - standard) * (clamped - STANDARD_QUALITY) / (100 - STANDARD_QUALITY)
            }
        }
    }
}

private const val COMPRESSION_ESTIMATE_PREFIX = "im.voyage.local_estimated_"

/** [content] without the compression estimate, wherever in it the media sits: gallery items, an edit's new content. */
@Suppress("UNCHECKED_CAST")
internal fun withoutCompressionEstimate(content: Content): Content = content
        .filterKeys { !it.startsWith(COMPRESSION_ESTIMATE_PREFIX) }
        .mapValues { (_, value) ->
            when (value) {
                is Map<*, *> -> withoutCompressionEstimate(value as Content)
                is List<*> -> value.map { item -> (item as? Map<*, *>)?.let { withoutCompressionEstimate(it as Content) } ?: item }
                else -> value
            }
        }

@Suppress("UNCHECKED_CAST")
internal fun restorePreparedMediaEcho(current: Content?, original: Content?, prepared: Content?, galleryItemIndex: Int?): Content? {
    if (current == null || original == null || prepared == null) return current
    val result = current.toMutableMap()
    fun Content.mediaUrl() = get("url") ?: (get("file") as? Map<*, *>)?.get("url")
    val url = prepared.mediaUrl()
    if (url != null && current.mediaUrl() == url) {
        (original.keys + prepared.keys).filter { it != "m.new_content" && original[it] != prepared[it] }.forEach { key ->
            if (current[key] == prepared[key]) {
                if (original.containsKey(key)) result[key] = original.getValue(key) else result.remove(key)
            }
        }
    }
    val itemsKey = MessageGalleryContent.ITEMS_JSON_KEY
    if (galleryItemIndex != null) {
        val items = current[itemsKey] as? List<Content>
        val before = (original[itemsKey] as? List<Content>)?.getOrNull(galleryItemIndex)
        val local = (prepared[itemsKey] as? List<Content>)?.getOrNull(galleryItemIndex)
        if (items != null && galleryItemIndex in items.indices) {
            result[itemsKey] = items.toMutableList().also {
                it[galleryItemIndex] = restorePreparedMediaEcho(items[galleryItemIndex], before, local, null) ?: items[galleryItemIndex]
            }
        }
    }
    val newContent = current["m.new_content"] as? Content
    if (newContent != null) {
        result["m.new_content"] = restorePreparedMediaEcho(newContent, original["m.new_content"] as? Content,
                prepared["m.new_content"] as? Content, galleryItemIndex) ?: newContent
    }
    return result
}

internal val ContentAttachmentData.uploadImageQuality: Int
    get() = imageEncoderQuality ?: UploadContentTaskBody.imageQualityFor(compressionQuality ?: UploadContentTaskBody.STANDARD_QUALITY)

internal val ContentAttachmentData.uploadVideoBitrate: Int?
    get() = compressionBitrate ?: compressionQuality?.let { UploadContentTaskBody.videoBitrateFor(it) }
