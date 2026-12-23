package mirror.android

import android.graphics.Bitmap
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal const val tryOnEnabled = true
private const val endpoint = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/try-on"
private const val maxImage = 2_000_000
private const val maxResult = 8_000_000

private fun jpeg(image: ImageBitmap): ByteArray {
    val source = image.asAndroidBitmap()
    val ratio = minOf(1f, 1200f / maxOf(source.width,source.height))
    val bitmap = if(ratio < 1f) Bitmap.createScaledBitmap(source,maxOf(1,(source.width*ratio).toInt()),maxOf(1,(source.height*ratio).toInt()),true) else source
    try {
        for(quality in listOf(88,75,60)) {
            val out=ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG,quality,out))
            if(out.size()<=maxImage)return out.toByteArray()
        }
        error("Photo too large. Choose a smaller image.")
    } finally { if(bitmap !== source) bitmap.recycle() }
}

internal suspend fun generateTryOn(person:ImageBitmap, garment:ImageBitmap, token:String, category:String, photoType:String):ImageBitmap =
    renderTryOn(person,garment,token,category,photoType,null)

internal suspend fun generateCatalogTryOn(person:ImageBitmap, token:String, catalogId:String):ImageBitmap =
    renderTryOn(person,null,token,null,null,catalogId)

private suspend fun renderTryOn(person:ImageBitmap, garment:ImageBitmap?, token:String, category:String?, photoType:String?, catalogId:String?):ImageBitmap = withContext(Dispatchers.IO) {
    require(token.length in 32..256 && token.none { it.isWhitespace() }) { "SWAY session unavailable." }
    if(catalogId!=null)require(catalogId.matches(Regex("[A-Za-z0-9_-]{1,80}"))) else require(garment!=null && category in listOf("tops","bottoms","one-pieces") && photoType in listOf("flat-lay","model"))
    val boundary="sway-"+UUID.randomUUID().toString()
    val body=ByteArrayOutputStream()
    fun text(value:String) { body.write(value.toByteArray(Charsets.UTF_8)) }
    fun field(name:String,value:String) { text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n") }
    fun file(name:String,image:ImageBitmap) { text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"$name.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n");body.write(jpeg(image));text("\r\n") }
    field("sample_consent","true");file("person",person)
    if(catalogId!=null)field("catalog_item",catalogId)
    else {field("category",requireNotNull(category));field("photo_type",requireNotNull(photoType));file("garment",requireNotNull(garment))}
    text("--$boundary--\r\n")
    val payload=body.toByteArray()
    val conn=URL(if(catalogId!=null) endpoint.substringBeforeLast("/")+"/beta/catalog-try-on" else endpoint).openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects=false;conn.requestMethod="POST";conn.connectTimeout=10000;conn.readTimeout=195000;conn.doOutput=true
        conn.setRequestProperty("Authorization","Bearer $token");conn.setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary");conn.setFixedLengthStreamingMode(payload.size)
        conn.outputStream.use { it.write(payload) }
        when(conn.responseCode) {
            200 -> Unit
            401 -> error("Your SWAY beta session is not authorized.")
            403 -> error("This retailer garment is no longer approved for try-on.")
            429 -> error("Try-on allowance reached or GPU queue busy. Try again later.")
            503 -> error("Cloud preview is paused or not configured.")
            else -> error("Couldn't create a preview. Please try again later.")
        }
        check(conn.contentType?.substringBefore(';') in listOf("image/jpeg","image/png","image/webp")) { "Unexpected preview format." }
        val bytes=conn.inputStream.use { input ->
            val out=ByteArrayOutputStream();val buffer=ByteArray(8192)
            while(true){val n=input.read(buffer);if(n<0)break;check(out.size()+n<=maxResult){"Preview too large."};out.write(buffer,0,n)}
            out.toByteArray()
        }
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
        check(options.outWidth in 1..2048 && options.outHeight in 1..2048){"Unexpected preview dimensions."}
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        val ratio = minOf(1f, 1200f / maxOf(decoded.width, decoded.height))
        if (ratio == 1f) decoded.asImageBitmap() else {
            val scaled = Bitmap.createScaledBitmap(decoded, maxOf(1,(decoded.width*ratio).toInt()), maxOf(1,(decoded.height*ratio).toInt()), true)
            if (scaled !== decoded) decoded.recycle()
            scaled.asImageBitmap()
        }
    } finally { conn.disconnect() }
}

private const val keyAlias = "sway.beta.session.v1"
@Synchronized private fun sessionToken(context: Context): String {
    val prefs = context.getSharedPreferences("sway_beta_session", Context.MODE_PRIVATE)
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val encoded = prefs.getString("token", null)
    if (encoded != null) {
        val key = store.getKey(keyAlias, null) as? SecretKey ?: error("SWAY session unavailable.")
        val parts = encoded.split(":")
        check(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }
    val key = (store.getKey(keyAlias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        generateKey()
    }
    val token = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
    val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(token.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    check(prefs.edit().putString("token", encrypted).commit()) { "Could not save your SWAY session." }
    return token
}

internal suspend fun getOrEnrollBetaSession(context: Context): String = withContext(Dispatchers.IO) {
    val token = sessionToken(context)
    check(token.matches(Regex("[a-f0-9]{64}"))) { "SWAY session unavailable." }
    val conn = URL(endpoint.substringBeforeLast("/") + "/beta/session").openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("Authorization", "Bearer $token")
        when (conn.responseCode) {
            200 -> token
            401 -> error("Your SWAY beta session is not authorized.")
            403 -> error("This retailer garment is no longer approved for try-on.")
            429 -> error("Beta enrollment is full or busy. Try again later.")
            else -> error("Try-on beta is not open yet.")
        }
    } finally { conn.disconnect() }
}

