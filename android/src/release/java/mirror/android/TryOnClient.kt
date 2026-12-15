package mirror.android
import androidx.compose.ui.graphics.ImageBitmap
internal const val tryOnEnabled = false
internal suspend fun generateTryOn(person:ImageBitmap, garment:ImageBitmap, token:String):ImageBitmap = error("Development service disabled in release builds")
