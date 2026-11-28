package io.github.foadsf.parallax

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object Exporter {
    /** Zips the whole scan folder (a ready COLMAP project plus PLY clouds) and returns the chooser Intent. */
    fun prepareShareIntent(ctx: Context, scan: Scan): Intent {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val zip = File(dir, "parallax-${scan.name}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            scan.dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { f ->
                z.putNextEntry(ZipEntry("parallax-${scan.name}/" + f.relativeTo(scan.dir).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", zip)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            // ClipData carries the read grant to the system chooser too (for its preview).
            clipData = ClipData.newRawUri(zip.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share scan")
    }

    /** Saves the JPEGs and capture metadata for any scan, including scans with no reconstruction. */
    fun savePhotosToDownloads(ctx: Context, scan: Scan): String? {
        val photos = scan.imagesDir.listFiles { file -> file.isFile && file.extension == "jpg" }
            ?.sortedBy { it.name }.orEmpty()
        if (photos.isEmpty()) return null
        val loaded = scan.load()
        val cameras = loaded?.cameras.orEmpty().associateBy { it.index }
        val images = loaded?.images.orEmpty().associateBy { it.file }
        // Older scans have the camera IDs and intrinsics but no physical focal length.
        val lenses = if (cameras.values.any { it.focalMm == null }) {
            runCatching { CameraProbe.lenses(ctx.getSystemService(CameraManager::class.java)) }
                .getOrDefault(emptyList()).associateBy { it.openId to it.physicalId }
        } else emptyMap()
        val name = "parallax-${scan.name}-photos.zip"
        return saveDownload(ctx, name, "application/zip") { output ->
            val copy = File.createTempFile("parallax-exif-", ".jpg", ctx.cacheDir)
            try {
                ZipOutputStream(output.buffered()).use { zip ->
                    for (photo in photos) {
                        val image = images[photo.name]
                        val camera = cameras[image?.camera ?: if (photo.name.startsWith("s_")) 1 else 0]
                        val focalMm = camera?.let { it.focalMm ?: lenses[it.cameraId to it.physicalId]?.focalMm }
                        photo.copyTo(copy, overwrite = true)
                        val tagged = try {
                            writePhotoExif(copy, camera, image, focalMm)
                            copy
                        } catch (e: IOException) {
                            // Let a damaged image be recovered as-is even if its metadata cannot be written.
                            Log.w("Parallax", "Could not write EXIF for ${photo.name}", e)
                            photo
                        }
                        zip.putNextEntry(ZipEntry("images/${photo.name}"))
                        tagged.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    if (scan.meta.isFile) {
                        zip.putNextEntry(ZipEntry("scan.json"))
                        scan.meta.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            } finally {
                copy.delete()
            }
        }
    }

    /** Copies the selected (or best) point cloud to the public Downloads folder; returns its display name. */
    fun saveToDownloads(ctx: Context, scan: Scan, preferDense: Boolean = true): String? {
        val src = (if (preferDense) scan.bestCloud else scan.sparse.takeIf { it.exists() } ?: scan.bestCloud) ?: return null
        val name = "parallax-${scan.name}-${src.nameWithoutExtension}.ply"
        return saveDownload(ctx, name, "application/octet-stream") { out ->
            src.inputStream().use { it.copyTo(out) }
        }
    }

    private fun saveDownload(ctx: Context, name: String, mimeType: String, write: (OutputStream) -> Unit): String? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(downloads, values) ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open download")
            out.use(write)
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) throw IOException("Could not publish download")
            runCatching {
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: name
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.w("Parallax", "Could not save $name to Downloads", e)
            null
        }
    }
}
