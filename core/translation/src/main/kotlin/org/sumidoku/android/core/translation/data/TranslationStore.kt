package org.sumidoku.android.core.translation.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.sumidoku.android.core.translation.model.PageTranslation
import org.sumidoku.android.core.translation.model.PageTranslationKey

@Entity(tableName = "page_translations")
data class PageTranslationEntity(
    @PrimaryKey val key: String,
    val profileId: Long,
    val chapterId: Long,
    val pageIndex: Long,
    val json: String,
    val createdAtMs: Long,
    val lastAccessMs: Long,
)

@Dao
interface TranslationCacheDao {
    @Query("SELECT * FROM page_translations WHERE key = :key")
    suspend fun get(key: String): PageTranslationEntity?

    @Query("SELECT * FROM page_translations WHERE key IN (:keys)")
    suspend fun getMany(keys: List<String>): List<PageTranslationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: PageTranslationEntity)

    @Query("UPDATE page_translations SET lastAccessMs = :nowMs WHERE key = :key")
    suspend fun touch(key: String, nowMs: Long)

    @Query("DELETE FROM page_translations WHERE key = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM page_translations WHERE profileId = :profileId")
    suspend fun clearProfile(profileId: Long)

    @Query("SELECT COUNT(*) FROM page_translations")
    suspend fun count(): Int

    @Query("SELECT key FROM page_translations ORDER BY lastAccessMs ASC LIMIT :count")
    suspend fun oldestKeys(count: Int): List<String>

    @Query("DELETE FROM page_translations WHERE key IN (:keys)")
    suspend fun deleteMany(keys: List<String>)
}

@Database(entities = [PageTranslationEntity::class], version = 1, exportSchema = false)
abstract class TranslationDatabase : RoomDatabase() {
    abstract fun dao(): TranslationCacheDao
}

/** Independent, non-destructive database: catalog migrations can never discard paid translations. */
@Singleton
class TranslationStore @Inject constructor(private val dao: TranslationCacheDao) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun get(key: PageTranslationKey): PageTranslation? {
        val cacheKey = key.cacheKey()
        val row = dao.get(cacheKey) ?: return null
        val decoded = runCatching { json.decodeFromString<PageTranslation>(row.json) }.getOrNull()
        if (decoded != null) dao.touch(cacheKey, System.currentTimeMillis())
        return decoded
    }

    /** Batch read for visible-page/prefetch scheduling; corrupt rows are skipped independently. */
    suspend fun getMany(keys: List<PageTranslationKey>): Map<String, PageTranslation> {
        if (keys.isEmpty()) return emptyMap()
        val rows = dao.getMany(keys.map { it.cacheKey() }).associateBy { it.key }
        val now = System.currentTimeMillis()
        return buildMap {
            keys.forEach { key ->
                val cacheKey = key.cacheKey()
                val row = rows[cacheKey] ?: return@forEach
                val decoded = runCatching {
                    json.decodeFromString<PageTranslation>(row.json)
                }.getOrNull() ?: return@forEach
                put(cacheKey, decoded)
                dao.touch(cacheKey, now)
            }
        }
    }

    suspend fun put(key: PageTranslationKey, translation: PageTranslation) {
        val now = System.currentTimeMillis()
        dao.put(
            PageTranslationEntity(
                key = key.cacheKey(), profileId = key.profileId, chapterId = key.chapterId,
                pageIndex = key.pageIndex, json = json.encodeToString(translation),
                createdAtMs = translation.createdAtMs, lastAccessMs = now,
            ),
        )
        val overflow = dao.count() - MAX_PAGES
        if (overflow > 0) dao.deleteMany(dao.oldestKeys(overflow))
    }

    suspend fun delete(key: PageTranslationKey) = dao.delete(key.cacheKey())
    suspend fun clearProfile(profileId: Long) = dao.clearProfile(profileId)

    private companion object {
        const val MAX_PAGES = 240
    }
}
