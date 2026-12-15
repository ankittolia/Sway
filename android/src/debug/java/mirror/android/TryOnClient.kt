package mirror.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

internal const val tryOnEnabled = true

private fun jpeg(image: ImageBitmap): String {
    val bitmap = image.asAndroidBitmap()
    val ratio = minOf(1f, 1200f / maxOf(bitmap.width, bitmap.height))
    val resized = if (ratio < 1f) Bitmap.createScaledBitmap(bitmap, maxOf(1,(bitmap.width*ratio).toInt()), maxOf(1,(bitmap.height*ratio).toInt()), true) else bitmap
    val bytes = ByteArrayOutputStream()
    check(resized.compress(Bitmap.CompressFormat.JPEG, 88, bytes))
    require(bytes.size() <= 5_000_000)
    return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
}

internal suspend fun generateTryOn(person:ImageBitmap, garment:ImageBitmap, token:String):ImageBitmap = withContext(Dispatchers.IO) {
    require(token.length >= 32 && token.none { it.isWhitespace() })
    val request = JSONObject().put("person",jpeg(person)).put("garment",jpeg(garment)).put("consent",true).toString().toByteArray(Charsets.UTF_8)
    val conn = URL("http://127.0.0.1:8765/v1/try-on").openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects=false
        conn.requestMethod="POST"
        conn.connectTimeout=10000
        conn.readTimeout=200000
        conn.doOutput=true
        conn.setRequestProperty("Authorization","Bearer "+token)
        conn.setRequestProperty("Content-Type","application/json")
        conn.setFixedLengthStreamingMode(request.size)
        conn.outputStream.use { it.write(request) }
        check(conn.responseCode==200) { "Server returned "+conn.responseCode }
        val raw=conn.inputStream.use { input ->
            val out=ByteArrayOutputStream()
            val buf=ByteArray(8192)
            while(true){val n=input.read(buf);if(n<0)break;check(out.size()+n<=25_000_000);out.write(buf,0,n)}
            out.toString("UTF-8")
        }
        val decoded=Base64.decode(JSONObject(raw).getString("image"),Base64.DEFAULT)
        requireNotNull(BitmapFactory.decodeByteArray(decoded,0,decoded.size)).asImageBitmap()
    } finally { conn.disconnect() }
}
