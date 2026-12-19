package org.fossify.gallery.interfaces

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.fossify.gallery.models.MediaHash

@Dao
interface MediaHashDao {
    @Query("SELECT * FROM media_hashes")
    fun getAll(): List<MediaHash>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(hashes: List<MediaHash>)

    @Query("DELETE FROM media_hashes WHERE full_path = :path")
    fun deleteByPath(path: String)

    @Query("DELETE FROM media_hashes WHERE full_path IN (:paths)")
    fun deleteByPaths(paths: List<String>)

    @Query("DELETE FROM media_hashes")
    fun clearAll()
}
