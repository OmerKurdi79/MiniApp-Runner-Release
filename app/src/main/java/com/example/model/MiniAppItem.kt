package com.example.model

import androidx.compose.runtime.Immutable

@Immutable
data class MiniAppItem(
    val id: String,
    val title: String,
    val path: String,
    val folderName: String,
    val isSample: Boolean,
    val sizeBytes: Long = 0L,
    val lastModified: Long = System.currentTimeMillis(),
    val description: String = "",
    val iconPath: String? = null,
    val storageId: String = "",
    val folderTotalBytes: Long = sizeBytes,
    val fileCount: Int = 1,
    val isFolderApp: Boolean = false,
    val appRootPath: String = id
)
