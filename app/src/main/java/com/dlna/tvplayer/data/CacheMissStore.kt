package com.dlna.tvplayer.data

import android.database.sqlite.SQLiteDatabase

/** 影片缓存键的连续未命中计数存储；成功匹配时归零。 */
interface CacheMissStore {
    fun increment(titleKey: String, now: Long): Int
    fun reset(titleKey: String)
    fun count(titleKey: String): Int
    fun keysAtLeast(threshold: Int): List<String>
    fun delete(titleKey: String)
}

class SqliteCacheMissStore(private val db: SQLiteDatabase) : CacheMissStore {

    override fun increment(titleKey: String, now: Long): Int {
        db.beginTransaction()
        try {
            // minSdk 22 的 SQLite 不支持 UPSERT，使用先插入再自增两步保证兼容。
            db.execSQL(
                "INSERT OR IGNORE INTO ${MediaSchema.TABLE_CACHE_MISSES}" +
                    "(title_key, miss_count, last_attempt_at) VALUES(?, 0, ?)",
                arrayOf(titleKey, now),
            )
            db.execSQL(
                "UPDATE ${MediaSchema.TABLE_CACHE_MISSES}" +
                    " SET miss_count = miss_count + 1, last_attempt_at = ? WHERE title_key = ?",
                arrayOf(now, titleKey),
            )
            val count = count(titleKey)
            db.setTransactionSuccessful()
            return count
        } finally {
            db.endTransaction()
        }
    }

    override fun reset(titleKey: String) {
        db.delete(MediaSchema.TABLE_CACHE_MISSES, "title_key = ?", arrayOf(titleKey))
    }

    override fun count(titleKey: String): Int =
        db.rawQuery(
            "SELECT miss_count FROM ${MediaSchema.TABLE_CACHE_MISSES} WHERE title_key = ?",
            arrayOf(titleKey),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    override fun keysAtLeast(threshold: Int): List<String> =
        db.rawQuery(
            "SELECT title_key FROM ${MediaSchema.TABLE_CACHE_MISSES} WHERE miss_count >= ?",
            arrayOf(threshold.toString()),
        ).use { cursor ->
            ArrayList<String>(cursor.count).apply {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    override fun delete(titleKey: String) {
        db.delete(MediaSchema.TABLE_CACHE_MISSES, "title_key = ?", arrayOf(titleKey))
    }
}
