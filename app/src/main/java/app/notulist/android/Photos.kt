package app.notulist.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File

/** Foto's toevoegen: verkleind tot max. 2048 px (genoeg om dia's te lezen), juist gedraaid, als JPEG in de vergadermap. */
object Photos {
    private const val MAX = 2048

    fun add(ctx: Context, meetingId: String, uri: Uri, atSec: Int?): Boolean = try {
        val dir = Store.dir(meetingId)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX) sample *= 2
        var bmp = ctx.contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IllegalStateException("geen afbeelding")
        val rotation = ctx.contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val scale = minOf(1f, MAX.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotation != 0f || scale < 1f) {
            val mx = Matrix().apply { postScale(scale, scale); postRotate(rotation) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mx, true)
        }
        var n = 0
        while (File(dir, "foto_%03d.jpg".format(n)).exists()) n++
        val name = "foto_%03d.jpg".format(n)
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        Store.update(meetingId) { it.copy(photos = it.photos + Photo(name, atSec)) }
        Log.write("foto toegevoegd: $name (${bmp.width}x${bmp.height}${atSec?.let { ", op " + Prompts.fmt(it) } ?: ""})")
        true
    } catch (e: Exception) {
        Log.crash("foto toevoegen", e)
        false
    }

    fun remove(meetingId: String, p: Photo) {
        File(Store.dir(meetingId), p.file).delete()
        Store.update(meetingId) { m -> m.copy(photos = m.photos.filter { it.file != p.file }) }
        Log.write("foto weggehaald: ${p.file}")
    }

    /** Leeg bestand voor de camera-app (via FileProvider). */
    fun cameraTarget(ctx: Context): File = File(ctx.cacheDir, "camera.jpg").apply { delete() }
}
