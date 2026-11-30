package us.easyconnect.pcremote.controller.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.easyconnect.pcremote.controller.model.CropArea
import java.io.IOException

/** The crop frame's size relative to the screen; the rest shows what's cut off. */
private const val FRAME_FRACTION = 0.72f

/**
 * Full screen: drag and pinch the image under a frame shaped like the screen.
 *
 * @param onDone receives the cropped image, encoded for the layout.
 */
@Composable
fun CropScreen(source: Bitmap, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val image = remember(source) { source.asImageBitmap() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }
    // Starts over if the screen changes shape, as the frame does.
    val area = remember(source, size) {
        mutableStateOf(
            if (size.width > 0 && size.height > 0) {
                CropArea(source.width, source.height, size.width.toFloat() / size.height)
            } else {
                null
            },
        )
    }

    BackHandler(onBack = onCancel)

    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { size = it }) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(area) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val current = area.value ?: return@detectTransformGestures
                        area.value = current.transformed(
                            panX = pan.x,
                            panY = pan.y,
                            zoomBy = zoom,
                            focusX = centroid.x - this.size.width / 2f,
                            focusY = centroid.y - this.size.height / 2f,
                            viewWidth = this.size.width * FRAME_FRACTION,
                        )
                    }
                },
        ) {
            val crop = area.value ?: return@Canvas
            val frame = Rect(
                Offset(this.size.width, this.size.height) * ((1 - FRAME_FRACTION) / 2),
                this.size * FRAME_FRACTION,
            )
            val scale = frame.width / crop.width
            withTransform({
                translate(frame.left - crop.left * scale, frame.top - crop.top * scale)
                scale(scale, scale, pivot = Offset.Zero)
            }) { drawImage(image) }

            val shade = Color.Black.copy(alpha = 0.65f)
            drawRect(shade, Offset.Zero, Size(this.size.width, frame.top))
            drawRect(shade, Offset(0f, frame.bottom), Size(this.size.width, this.size.height - frame.bottom))
            drawRect(shade, Offset(0f, frame.top), Size(frame.left, frame.height))
            drawRect(shade, Offset(frame.right, frame.top), Size(this.size.width - frame.right, frame.height))
            drawRect(Color.White, frame.topLeft, frame.size, style = Stroke(2.dp.toPx()))
        }

        Text(
            "Drag to move, pinch to zoom",
            color = Color.White,
            fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        )
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(8.dp)
                .background(Color(0xF2222532), RoundedCornerShape(24.dp))
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            Button(
                enabled = !saving && area.value != null,
                onClick = {
                    val crop = area.value ?: return@Button
                    saving = true
                    scope.launch {
                        try {
                            onDone(withContext(Dispatchers.Default) { encodeBackground(source, crop) })
                        } catch (e: IOException) {
                            saving = false
                            Toast.makeText(context, "Couldn't use it: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                },
            ) { Text(if (saving) "Saving…" else "Use image") }
        }
    }
}
