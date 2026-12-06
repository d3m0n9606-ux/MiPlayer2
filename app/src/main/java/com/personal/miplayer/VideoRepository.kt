package com.personal.miplayer

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val durationMs: Long,
    val size: Long,
    val folderId: String,
    val folderName: String,
    val dateAdded: Long,   // segundos
    val width: Int,
    val height: Int
)

object VideoRepository {
    /** Detecta todos los videos que Android tiene indexados en el teléfono. */
    fun load(context: Context): List<VideoItem> {
        val collection = if (Build.VERSION.SDK_INT >= 29)
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        val result = mutableListOf<VideoItem>()
        context.contentResolver.query(
            collection, projection, null, null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { c ->
            val idC = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeC = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val bidC = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bnameC = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val dateC = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val wC = c.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val hC = c.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            while (c.moveToNext()) {
                val id = c.getLong(idC)
                result += VideoItem(
                    id = id,
                    uri = ContentUris.withAppendedId(collection, id),
                    title = c.getString(nameC) ?: "Video",
                    durationMs = c.getLong(durC),
                    size = c.getLong(sizeC),
                    folderId = c.getString(bidC) ?: "0",
                    folderName = c.getString(bnameC) ?: "Otros",
                    dateAdded = c.getLong(dateC),
                    width = c.getInt(wC),
                    height = c.getInt(hC)
                )
            }
        }
        return result
    }
}
