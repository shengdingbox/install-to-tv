package com.tv.adbinstall

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * 把缓存目录里的 APK 以 content:// 形式交给系统安装器。
 * 只按文件名取文件，且拒绝带路径分隔符/上跳的名字。
 */
class ApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String = TYPE_APK

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment
        if (name.isNullOrEmpty() || name.contains("..") || name.contains("/")) {
            throw FileNotFoundException("bad name")
        }
        val file = File(context!!.cacheDir, name)
        if (!file.exists()) {
            throw FileNotFoundException(file.absolutePath)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        /** provider 的 authority，需与 AndroidManifest 保持一致。 */
        const val AUTHORITY = "com.tv.adbinstall.apk"

        private const val TYPE_APK = "application/vnd.android.package-archive"

        /** 为缓存目录里的 APK 生成 content:// URI。 */
        @JvmStatic
        fun uriFor(file: File): Uri = Uri.parse("content://$AUTHORITY/" + Uri.encode(file.name))
    }
}
