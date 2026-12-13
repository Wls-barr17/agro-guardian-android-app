package fpv.agroguardian.data

import android.database.Cursor

internal fun Cursor.getStringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
internal fun Cursor.getLongOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)
internal fun Cursor.getIntOrNull(index: Int): Int? = if (isNull(index)) null else getInt(index)
internal fun Cursor.getDoubleOrNull(index: Int): Double? = if (isNull(index)) null else getDouble(index)
