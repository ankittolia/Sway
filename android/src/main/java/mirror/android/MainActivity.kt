package mirror.android

import android.os.Bundle
import android.content.Context
import android.net.Uri
import android.graphics.ImageDecoder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mirror.Session
import mirror.Vote

class MainActivity : ComponentActivity() {
 override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { MaterialTheme(colorScheme = lightColorScheme(primary=Color(0xFF293D32), background=Color(0xFFF5F2EA))) { Discover() } } }
}
@Composable fun Discover() {
 val context = LocalContext.current
 val prefs = remember { context.getSharedPreferences("sway_discovery", Context.MODE_PRIVATE) }
 val session = remember { Session().apply { restore(prefs.getString("snapshot", "") ?: "") } };
 var category by remember { mutableStateOf(session.category) }; var budget by remember { mutableFloatStateOf(session.budgetCents / 100f) }
 var profile by remember { mutableStateOf(false) }; var photo by remember { mutableStateOf<Uri?>(null) }; var preview by remember { mutableStateOf<ImageBitmap?>(null) }
 var photoError by remember { mutableStateOf(false) }
 val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if(it != null) photo = it }
 LaunchedEffect(photo) { preview = null; photoError = false; val uri = photo ?: return@LaunchedEffect; val bitmap = withContext(Dispatchers.IO) { runCatching { if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ -> val sample = (maxOf(info.size.width, info.size.height) / 1000).coerceAtLeast(1); decoder.setTargetSampleSize(sample); decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }.asImageBitmap() else null }.getOrNull() }; preview = bitmap; photoError = bitmap == null }
  var revision by remember { mutableIntStateOf(0) }; var saved by remember { mutableStateOf(false) }
 var dx by remember { mutableFloatStateOf(0f) }; var dy by remember { mutableFloatStateOf(0f) }
 val product = remember(revision) { session.current() }; val count = remember(revision) { session.savedCount() }
 fun refresh() { prefs.edit().putString("snapshot", session.snapshot()).apply(); revision++ }
 fun vote(v: Vote) { session.vote(v); refresh(); dx=0f; dy=0f }
 Scaffold(containerColor=Color(0xFFF5F2EA)) { padding -> Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
 Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) { Text("sway.", fontFamily=FontFamily.Serif,fontSize=44.sp); TextButton(onClick={saved=!saved}) { Text(if(saved) "Discover" else "Saved $count") } }
 Text(if(saved) "YOUR COLLECTION" else "THE DAILY EDIT", letterSpacing=3.sp)
 TextButton(onClick={profile=true}) { Text("Your fitting profile") }
 if(profile) { AlertDialog(onDismissRequest={profile=false}, title={Text("Your fitting profile")}, text={Column { preview?.let { Image(it, contentDescription="Selected body photo", modifier=Modifier.fillMaxWidth().height(220.dp), contentScale=ContentScale.Fit) }; Text("Preview only. No photo upload."); if(photoError) Text("Photo unavailable on this device."); TextButton(onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}) { Text("Choose full-body photo") }; TextButton(onClick={photo=null;preview=null}) { Text("Remove photo") }; TextButton(onClick={session.reset();category=session.category;budget=session.budgetCents/100f;refresh()}) { Text("Reset saved preferences") } }}, confirmButton={TextButton(onClick={profile=false}){Text("Done")}}) }
 if(!saved) { Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) { listOf("All","Jackets","Shirts","Pants").forEach { c -> FilterChip(selected=category==c,onClick={category=c;session.updateCategory(c);refresh()},label={Text(c)}) } }; Text("Budget $${budget.toInt()}"); Slider(value=budget,onValueChange={budget=it;session.updateBudget((it*100).toInt());refresh()},valueRange=25f..250f,steps=44) }
 if(saved) { Text(remember(revision){session.savedTitles()}.ifBlank { "Your saved looks appear here." }) }
 else if(product != null) {
 Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { translationX=dx; translationY=dy; rotationZ=dx/25f }.background(Color(0xFFD6D4C4), RoundedCornerShape(28.dp)).pointerInput(product.id) { detectDragGestures(onDragCancel={dx=0f;dy=0f},onDragEnd={ when { dy < -120 && kotlin.math.abs(dy)>kotlin.math.abs(dx) -> vote(Vote.LOVE); dx>120 -> vote(Vote.LIKE); dx< -120 -> vote(Vote.PASS); else -> { dx=0f;dy=0f } } }) { change, amount -> change.consume(); dx+=amount.x; dy+=amount.y } }, contentAlignment=Alignment.Center) { Text("SAMPLE LOOK",letterSpacing=4.sp) }
 Text(product.title, fontFamily=FontFamily.Serif,fontSize=30.sp); Text("Illustrative catalog · ${product.cents/100.0} USD")
 Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceEvenly) { OutlinedButton(onClick={vote(Vote.PASS)}){Text("Pass")}; OutlinedButton(onClick={vote(Vote.LOVE)}){Text("Love")}; Button(onClick={vote(Vote.LIKE)}){Text("Save")} }
 } else { Text("Your edit is complete",fontSize=28.sp); Text("Explore saved looks or undo your last choice.") }
 TextButton(onClick={session.undo();refresh()}){Text("Undo last swipe")}
 Text("Prototype · no live catalog or AI rendering", style=MaterialTheme.typography.labelSmall)
 } }
}
