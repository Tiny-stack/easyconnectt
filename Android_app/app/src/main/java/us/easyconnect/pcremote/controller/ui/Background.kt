package us.easyconnect.pcremote.controller.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import us.easyconnect.pcremote.controller.model.CropArea
import us.easyconnect.pcremote.controller.model.LayoutJson
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max

/** Longer side of a picked image while cropping; bounds the memory it takes. */
private const val MAX_SOURCE_SIDE = 2560

/** Longer side of a saved background. */
private const val MAX_OUTPUT_SIDE = 1920

/** Preferred JPEG size; quality is lowered until the image fits. */
private const val TARGET_BYTES = 600 * 1024

/**
 * The full-screen backdrop of a layout, with [content] laid out clear of the
 * display cutout. The image also fills the cutout area.
 */
@Composable
fun ControllerSurface(background: String?, content: @Composable BoxScope.() -> Unit) {
    val image by produceState<ImageBitmap?>(null, background) {
        value = background?.let { withContext(Dispatchers.Default) { decodeBackground(it) } }
    }
    Box(Modifier.fillMaxSize().background(ControllerBackground)) {
        image?.let {
            Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout),
            content = content,
        )
    }
}

/** @return null if the data isn't a readable image. */
private fun decodeBackground(data: String): ImageBitmap? = try {
    val bytes = Base64.decode(data, Base64.DEFAULT)
    decodeSampled { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }?.asImageBitmap()
} catch (_: IllegalArgumentException) {
    null
} catch (_: OutOfMemoryError) {
    null
}

/** Decodes no larger than needed, whatever size the file claims to be. */
private fun decodeSampled(decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(options)
    val side = max(options.outWidth, options.outHeight)
    if (side <= 0) return null
    options.inSampleSize = 1
    while (side / options.inSampleSize > MAX_SOURCE_SIDE) options.inSampleSize *= 2
    options.inJustDecodeBounds = false
    return decode(options)
}

/** Reads a picked photo for cropping, upright and scaled down. Call off the UI thread. */
@Throws(IOException::class)
fun loadImage(context: Context, uri: Uri): Bitmap =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        loadWithImageDecoder(context, uri)
    } else {
        loadWithBitmapFactory(context, uri)
    }

/** ImageDecoder applies the photo's rotation itself. */
@RequiresApi(Build.VERSION_CODES.P)
private fun loadWithImageDecoder(context: Context, uri: Uri): Bitmap {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        // Hardware bitmaps can't be drawn into the cropped copy.
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val side = max(info.size.width, info.size.height)
        if (side > MAX_SOURCE_SIDE) {
            val scale = MAX_SOURCE_SIDE.toFloat() / side
            decoder.setTargetSize(
                max(1, (info.size.width * scale).toInt()),
                max(1, (info.size.height * scale).toInt()),
            )
        }
    }
}

private fun loadWithBitmapFactory(context: Context, uri: Uri): Bitmap {
    fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException("can't open the image")
    val bitmap = decodeSampled { options -> open().use { BitmapFactory.decodeStream(it, null, options) } }
        ?: throw IOException("not a readable image")
    val orientation = open().use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply { setRotate(-90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/** Cuts [area] out of [source] and encodes it for a layout file. Call off the UI thread. */
@Throws(IOException::class)
fun encodeBackground(source: Bitmap, area: CropArea): String {
    val (width, height) = area.outputSize(MAX_OUTPUT_SIDE)
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(ControllerBackground.toArgb()) // JPEG has no transparency
    val scale = width / area.width
    val placed = RectF(
        -area.left * scale,
        -area.top * scale,
        (source.width - area.left) * scale,
        (source.height - area.top) * scale,
    )
    canvas.drawBitmap(source, null, placed, Paint(Paint.FILTER_BITMAP_FLAG))
    val bytes = ByteArrayOutputStream()
    for (quality in intArrayOf(85, 75, 65, 50, 35)) {
        bytes.reset()
        if (!out.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) {
            throw IOException("can't encode the image")
        }
        if (bytes.size() <= TARGET_BYTES) break
    }
    val data = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    if (data.length > LayoutJson.MAX_BACKGROUND_CHARS) throw IOException("the image is too detailed")
    return data
}
