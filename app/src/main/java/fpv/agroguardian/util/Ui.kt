package fpv.agroguardian.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

fun Context.toast(message: String, long: Boolean = false) =
    Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

/**
 * Pads [view] by the system bars and the keyboard. Since targetSdk 35 Android draws apps edge to
 * edge, so each root view must make room for the status and navigation bars itself.
 */
fun View.applySystemBarPadding(top: Boolean = true, bottom: Boolean = true) {
    val initialTop = paddingTop
    val initialBottom = paddingBottom
    val initialLeft = paddingLeft
    val initialRight = paddingRight
    ViewCompat.setOnApplyWindowInsetsListener(this) { target, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        target.updatePadding(
            left = initialLeft + bars.left,
            right = initialRight + bars.right,
            top = initialTop + if (top) bars.top else 0,
            bottom = initialBottom + if (bottom) maxOf(bars.bottom, ime.bottom) else 0,
        )
        insets
    }
    if (isAttachedToWindow) ViewCompat.requestApplyInsets(this)
}

/** Decodes a JPEG downscaled so its longest side is at most [maxSide] pixels. */
fun decodeJpeg(bytes: ByteArray, maxSide: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

fun ViewGroup.inflater(): android.view.LayoutInflater = android.view.LayoutInflater.from(context)
