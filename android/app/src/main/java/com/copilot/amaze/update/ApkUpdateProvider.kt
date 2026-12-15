package com.copilot.amaze.update

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only [ContentProvider] serving only the single verified OTA APK staged
 * at `cacheDir/updates/copilot-update.apk` (zero external dependencies).
 */
class ApkUpdateProvider : ContentProvider() {

    private fun matches(uri: Uri): Boolean = uri.path == "/$PATH_SEGMENT"

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = if (matches(uri)) MIME_APK else null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        if (!matches(uri)) return null
        val ctx = context ?: return null
        val file = apkFile(ctx)
        if (!file.isFile) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { i ->
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> PATH_SEGMENT
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (!matches(uri)) throw FileNotFoundException("Unknown update URI: $uri")
        if (mode != "r") throw SecurityException("ApkUpdateProvider is read-only")
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val file = apkFile(ctx)
        if (!file.isFile) throw FileNotFoundException("Update APK not downloaded")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("ApkUpdateProvider is read-only")
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("ApkUpdateProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("ApkUpdateProvider is read-only")
    }

    companion object {
        const val MIME_APK = "application/vnd.android.package-archive"
        const val PATH_SEGMENT = "copilot-update.apk"
        const val RELATIVE_PATH = "updates/$PATH_SEGMENT"

        fun apkFile(ctx: Context): File = File(ctx.cacheDir, RELATIVE_PATH)

        fun uriFor(ctx: Context): Uri = Uri.Builder()
            .scheme("content")
            .authority("${ctx.packageName}.updateprovider")
            .appendPath(PATH_SEGMENT)
            .build()
    }
}
