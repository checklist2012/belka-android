package space.djparkour.belka

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Минимальный провайдер одного файла: скачанного обновления.
 * Нужен, чтобы системный установщик мог открыть APK по content:// —
 * file:// с targetSdk 35 запрещён, а AndroidX FileProvider мы не тащим.
 * Отдаёт только cacheDir/belka-update.apk и только с временным грантом из интента.
 */
class UpdateApkProvider : ContentProvider() {
    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, FILE_NAME, CODE)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? =
        if (matcher.match(uri) == CODE) "application/vnd.android.package-archive" else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (matcher.match(uri) != CODE || mode != "r") throw FileNotFoundException("belka-update.apk")
        val ctx = context ?: throw FileNotFoundException("belka-update.apk")
        val file = File(ctx.cacheDir, FILE_NAME)
        if (!file.isFile) throw FileNotFoundException("belka-update.apk")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        const val AUTHORITY = "space.djparkour.belka.updateprovider"
        const val FILE_NAME = "belka-update.apk"
        private const val CODE = 1
    }
}
