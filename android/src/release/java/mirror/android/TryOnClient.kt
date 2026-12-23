package mirror.android
import androidx.compose.ui.graphics.ImageBitmap
internal const val tryOnEnabled = false
internal suspend fun generateTryOn(person:ImageBitmap, garment:ImageBitmap, token:String, category:String, photoType:String):ImageBitmap = error("Development service disabled in release builds")
internal suspend fun getOrEnrollBetaSession(context: android.content.Context): String = error("Development service disabled in release builds")


internal suspend fun generateCatalogTryOn(person:ImageBitmap, token:String, catalogId:String):ImageBitmap = error("Development service disabled in release builds")
