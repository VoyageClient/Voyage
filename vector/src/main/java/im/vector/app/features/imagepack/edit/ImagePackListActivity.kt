/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.imagepack.edit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.view.isGone
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import im.vector.app.core.extensions.addFragment
import im.vector.app.core.files.isLocalMediaUri
import im.vector.app.core.intent.getMimeTypeFromUri
import im.vector.app.core.platform.SimpleFragmentActivity
import im.vector.app.core.platform.WaitingViewData
import im.vector.app.features.media.ImageContentRenderer
import im.vector.lib.core.utils.compat.getParcelableExtraCompat
import im.vector.lib.strings.CommonStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID

@Parcelize
data class ImagePackListArgs(
        val roomId: String?,
        val pickingSticker: Boolean = false,
        val pickerSourceRoomId: String? = null,
        val stickerImage: ImageContentRenderer.Data? = null,
) : Parcelable

@AndroidEntryPoint
class ImagePackListActivity : SimpleFragmentActivity() {

    private var preparingSticker = false
    private var preparationJob: Job? = null

    override fun initUiAndData() {
        super.initUiAndData()
        val args = intent.getParcelableExtraCompat<ImagePackListArgs>(EXTRA_ARGS)
        views.appBarLayout.isGone = args?.pickingSticker == true
        supportActionBar?.title = getString(if (args?.pickingSticker == true) CommonStrings.attachment_viewer_choose_pack else CommonStrings.image_pack_settings_title)
        if (isFirstCreation()) {
            if (args?.pickingSticker == true) {
                addFragment(views.container, ImagePackPickerFragment::class.java, args)
            } else {
                addFragment(views.container, ImagePackListFragment::class.java, args)
            }
        }
    }

    companion object {
        private const val EXTRA_ARGS = "EXTRA_ARGS"
        private val IMAGE_EXTENSIONS = setOf("png", "apng", "jpg", "jpeg", "gif", "webp", "bmp", "jxl")

        fun newIntent(context: Context, roomId: String?): Intent {
            return Intent(context, ImagePackListActivity::class.java).apply {
                putExtra(EXTRA_ARGS, ImagePackListArgs(roomId))
            }
        }

        fun newStickerPickerIntent(context: Context, sourceRoomId: String?, image: ImageContentRenderer.Data): Intent =
                Intent(context, ImagePackListActivity::class.java).apply {
                    putExtra(EXTRA_ARGS, ImagePackListArgs(roomId = null, pickingSticker = true, pickerSourceRoomId = sourceRoomId, stickerImage = image))
                }
    }

    fun openStickerEditor(pack: ManagedPack) {
        if (preparingSticker) return
        val image = intent.getParcelableExtraCompat<ImagePackListArgs>(EXTRA_ARGS)?.stickerImage ?: return
        preparingSticker = true
        updateWaitingView(WaitingViewData(getString(CommonStrings.attachment_viewer_preparing_sticker)))
        preparationJob = lifecycleScope.launch {
            val dir = newDraftDir(this@ImagePackListActivity)
            try {
                val draft = withContext(Dispatchers.IO) { createStickerDraft(image, dir) }
                startActivity(ImagePackEditActivity.newIntent(
                        this@ImagePackListActivity,
                        pack.roomId,
                        pack.stateKey ?: "",
                        draft = draft,
                        scrollToAddedImage = true,
                ))
                finish()
            } catch (cancellation: CancellationException) {
                dir.deleteRecursively()
                if (!isChangingConfigurations && !isFinishing) {
                    updateWaitingView(null)
                    preparingSticker = false
                }
                throw cancellation
            } catch (failure: Throwable) {
                dir.deleteRecursively()
                Timber.e(failure, "Add sticker: draft creation failed")
                updateWaitingView(null)
                preparingSticker = false
                Toast.makeText(this@ImagePackListActivity, CommonStrings.unknown_error, Toast.LENGTH_LONG).show()
            } finally {
                preparationJob = null
            }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (preparingSticker) preparationJob?.cancel() else super.onBackPressed()
    }

    private suspend fun createStickerDraft(image: ImageContentRenderer.Data, dir: File): PackDraft {
        val filenameExtension = image.filename.substringAfterLast('.', "").lowercase()
        val mimeType = image.mimeType?.takeIf { it.startsWith("image/") }
                ?: getMimeTypeFromUri(this, Uri.fromFile(File(image.filename)))?.takeIf { it.startsWith("image/") }
                ?: "image/png"
        val extension = filenameExtension.takeIf { it in IMAGE_EXTENSIONS }
                ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                ?: "png"
        val destination = File(dir, "sticker_${UUID.randomUUID()}.$extension")
        val localUrl = image.url?.takeIf { image.allowNonMxcUrls && it.isLocalMediaUri() }
        val input = when {
            image.preservedFile != null -> image.preservedFile.inputStream()
            localUrl != null -> contentResolver.openInputStream(Uri.parse(localUrl)) ?: throw IOException("Image unavailable")
            else -> activeSessionHolder.getActiveSession().fileService().downloadFile(
                    fileName = image.filename,
                    mimeType = image.mimeType,
                    url = image.url,
                    elementToDecrypt = image.elementToDecrypt,
            ).inputStream()
        }
        input.use { source -> destination.outputStream().use { source.copyTo(it) } }
        return PackDraft(
                dir = dir.path,
                images = listOf(DraftImage(
                        path = destination.path,
                        shortcode = sanitizeShortcode(image.filename.substringBeforeLast('.')),
                        mimeType = mimeType,
                        emoticon = false,
                        sticker = true,
                        compress = false,
                )),
        )
    }
}
