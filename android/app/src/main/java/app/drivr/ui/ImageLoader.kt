package app.drivr.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import app.drivr.places.await
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A small image loader for place photos (a few per card): OkHttp, decoded at about the size
 * shown, kept in memory. No image library needed.
 */
class ImageLoader(private val http: OkHttpClient) {
  private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
  }

  fun cached(key: String): Bitmap? = cache.get(key)

  suspend fun load(url: String, maxPx: Int = 900): Bitmap? {
    cache.get(url)?.let { return it }
    val bytes =
        runCatching {
              http.newCall(Request.Builder().url(url).build()).await { r -> if (r.isSuccessful) r.body.bytes() else null }
            }
            .getOrNull() ?: return null
    return withContext(Dispatchers.Default) { decode(bytes, maxPx) }?.also { cache.put(url, it) }
  }

  suspend fun loadFile(file: File, maxPx: Int = 900): Bitmap? {
    val key = file.absolutePath
    cache.get(key)?.let { return it }
    return withContext(Dispatchers.IO) { runCatching { decode(file.readBytes(), maxPx) }.getOrNull() }?.also { cache.put(key, it) }
  }

  private fun decode(bytes: ByteArray, maxPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
  }
}

/**
 * A picture from the web or from app storage. [preview] (screenshots, tests) skips loading.
 */
@Composable
fun AsyncPhoto(
    url: String?,
    file: File?,
    contentDescription: String?,
    modifier: Modifier,
    preview: ImageBitmap? = null,
) {
  val loader = remember { runCatching { app.drivr.AppModule.images }.getOrNull() }
  val key = url ?: file?.absolutePath
  var bitmap by remember(key) { mutableStateOf(preview ?: key?.let { loader?.cached(it)?.asImageBitmap() }) }
  var failed by remember(key) { mutableStateOf(false) }
  if (preview == null && loader != null && key != null) {
    LaunchedEffect(key) {
      if (bitmap == null) {
        val b = if (url != null) loader.load(url) else loader.loadFile(file!!)
        if (b == null) failed = true else bitmap = b.asImageBitmap()
      }
    }
  }
  Box(modifier.background(Drivr.cardBand), contentAlignment = Alignment.Center) {
    val b = bitmap
    if (b != null) Image(b, contentDescription, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    else if (!failed && preview == null) CircularProgressIndicator(Modifier.size(18.dp), color = Drivr.textMuted, strokeWidth = 2.dp)
  }
}
