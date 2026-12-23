package com.example.photosearch

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.nio.ByteBuffer

data class Hit(val uri: Uri, val score: Float)

class PhotoIndex(private val context: Context, private val clip: Clip) :
    SQLiteOpenHelper(context, "index.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE photos(id INTEGER PRIMARY KEY, modified INTEGER, vec BLOB)")
    }

    // A different model needs a fresh index
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        db.execSQL("DROP TABLE IF EXISTS photos")
        onCreate(db)
    }

    private fun uri(id: Long) =
        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    /** Indexes new or changed photos and forgets deleted ones. Returns the number that failed. */
    fun sync(cancelled: () -> Boolean, progress: (done: Int, total: Int) -> Unit): Int {
        val onDevice = LinkedHashMap<Long, Long>()
        val cursor = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_MODIFIED),
            null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC"
        ) ?: error("Could not read the photo library")
        cursor.use { while (it.moveToNext()) onDevice[it.getLong(0)] = it.getLong(1) }

        val indexed = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT id, modified FROM photos", null).use {
            while (it.moveToNext()) indexed[it.getLong(0)] = it.getLong(1)
        }
        for (id in indexed.keys - onDevice.keys) writableDatabase.delete("photos", "id=$id", null)

        val pending = onDevice.filter { indexed[it.key] != it.value }.toList()
        var failed = 0
        if (pending.isNotEmpty()) clip.warmUp()
        for ((i, item) in pending.withIndex()) {
            if (cancelled()) break
            val (id, modified) = item
            try {
                val bitmap = context.contentResolver.loadThumbnail(uri(id), Size(448, 448), null)
                val vec = clip.embedImage(bitmap, false) + clip.embedImage(bitmap, true)
                bitmap.recycle()
                val bytes = ByteBuffer.allocate(vec.size * 4)
                bytes.asFloatBuffer().put(vec)
                writableDatabase.replace("photos", null, ContentValues().apply {
                    put("id", id)
                    put("modified", modified)
                    put("vec", bytes.array())
                })
            } catch (e: Exception) {
                failed++
            }
            progress(i + 1, pending.size)
        }
        return failed
    }

    /** All indexed photos, best match first. */
    fun search(query: FloatArray): List<Hit> {
        val hits = ArrayList<Hit>()
        readableDatabase.rawQuery("SELECT id, vec FROM photos", null).use {
            while (it.moveToNext()) {
                val vec = ByteBuffer.wrap(it.getBlob(1)).asFloatBuffer()
                // Two views per photo: keep the better one
                var score = -1f
                for (start in 0 until vec.limit() step query.size) {
                    var dot = 0f
                    for (i in query.indices) dot += query[i] * vec.get(start + i)
                    if (dot > score) score = dot
                }
                hits.add(Hit(uri(it.getLong(0)), score))
            }
        }
        return hits.sortedByDescending { it.score }
    }
}
