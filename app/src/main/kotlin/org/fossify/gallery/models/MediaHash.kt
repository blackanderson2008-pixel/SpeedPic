package org.fossify.gallery.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "media_hashes", indices = [Index(value = ["full_path"], unique = true)])
data class MediaHash(
    @PrimaryKey(autoGenerate = true) var id: Long? = null,
    @ColumnInfo(name = "full_path") var fullPath: String,
    @ColumnInfo(name = "last_modified") var lastModified: Long,
    @ColumnInfo(name = "size") var size: Long,
    @ColumnInfo(name = "partial_hash") var partialHash: String? = null,
    @ColumnInfo(name = "full_hash") var fullHash: String? = null,
    @ColumnInfo(name = "dhash") var dhash: Long? = null,
    @ColumnInfo(name = "width") var width: Int = 0,
    @ColumnInfo(name = "height") var height: Int = 0
)
