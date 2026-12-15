@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package mirror.android

import android.os.Bundle
import android.content.Context
import android.graphics.ImageDecoder
import android.os.Build
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mirror.Session
import mirror.Vote
import mirror.Product

private val ink = Color(0xFF111311)
private val lime = Color(0xFFDCE7C5)
private val ivory = Color(0xFFF5F2EA)
private val feeds = listOf("For You", "Trending", "New", "Deals")
private val destinations = listOf("Discover", "Stylist", "Mirror", "Closet", "You")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Sway() }
    }
}

@Composable private fun Sway() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("sway_discovery", Context.MODE_PRIVATE) }
    val session = remember { Session().apply { restore(prefs.getString("snapshot", "") ?: "") } }
    var revision by remember { mutableIntStateOf(0) }
    var destination by remember { mutableStateOf("Discover") }
    var feed by remember { mutableStateOf("For You") }
    var light by remember { mutableStateOf(prefs.getBoolean("light", false)) }
    var category by remember { mutableStateOf(session.category) }
    var budget by remember { mutableFloatStateOf(session.budgetCents / 100f) }
    var query by remember { mutableStateOf("") }
    var filters by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var photoError by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) photo = it }
    LaunchedEffect(photo) {
        preview = null; photoError = false
        val uri = photo ?: return@LaunchedEffect
        val image = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 1000).coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap() else null
            }.getOrNull()
        }
        preview = image; photoError = image == null
    }
    fun refresh() { prefs.edit().putString("snapshot", session.snapshot()).apply(); revision++ }
    val product = remember(revision, feed, query) { session.currentFor(feed, query) }
    val saved = remember(revision) { session.saved() }
    val haptic = LocalHapticFeedback.current
    val bg = if (light) ivory else ink
    val panel = if (light) Color(0xFFE5E1D6) else Color(0xFF252925)
    val fg = if (light) ink else ivory
    val accent = if (light) Color(0xFF314D39) else lime
    val onAccent = if (light) Color.White else ink
    MaterialTheme(colorScheme = if (light) lightColorScheme(primary=accent,onPrimary=onAccent,background=bg,surface=panel,onSurface=fg,secondaryContainer=panel,onSecondaryContainer=fg) else darkColorScheme(primary=accent,onPrimary=onAccent,background=bg,surface=panel,onSurface=fg,secondaryContainer=panel,onSecondaryContainer=fg)) {
        Scaffold(containerColor=bg, bottomBar={
            Surface(shape=RoundedCornerShape(28.dp),color=panel,modifier=Modifier.padding(horizontal=12.dp,vertical=6.dp)) {
                NavigationBar(containerColor=Color.Transparent) {
                    destinations.forEachIndexed { i, name ->
                        NavigationBarItem(selected=destination==name,onClick={destination=name},icon={Text(listOf("▤","✦","◎","♡","○")[i],fontSize=22.sp)},label={Text(name,fontSize=10.sp)},colors=NavigationBarItemDefaults.colors(indicatorColor=accent,selectedIconColor=onAccent,selectedTextColor=fg,unselectedTextColor=fg))
                    }
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("sway.",fontSize=38.sp,fontWeight=FontWeight.Bold,color=fg)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={light=!light;prefs.edit().putBoolean("light",light).apply()}) { Text(if(light) "Dark" else "Light") }
                    TextButton(onClick={destination="Closet"}) { Text("Saved "+saved.size) }
                }
                when(destination) {
                    "Discover" -> {
                        TabRow(selectedTabIndex=feeds.indexOf(feed),containerColor=bg,contentColor=accent,modifier=Modifier.pointerInput(feed){
                            var drag=0f
                            detectHorizontalDragGestures(onDragStart={drag=0f},onDragEnd={
                                if(kotlin.math.abs(drag)>70) feed=feeds[(feeds.indexOf(feed)+if(drag<0) 1 else -1).coerceIn(0,feeds.lastIndex)]
                            }) { change,amount -> change.consume();drag+=amount }
                        }) { feeds.forEach { name -> Tab(selected=feed==name,onClick={feed=name},text={Text(name,fontSize=12.sp,maxLines=1)}) } }
                        OutlinedTextField(query,{query=it},modifier=Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(26.dp),placeholder={Text("Find your next look")},leadingIcon={Text("✦",color=accent)},trailingIcon={TextButton(onClick={filters=true}){Text("Filter")}})
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            listOf("All","Jackets","Shirts","Pants").forEach { c -> FilterChip(selected=category==c,onClick={category=c;session.updateCategory(c);refresh()},label={Text(c)},shape=RoundedCornerShape(24.dp)) }
                        }
                        Text(if(feed=="For You") "THE PERSONAL EDIT" else "SAMPLE SORT · NOT LIVE",fontSize=10.sp,letterSpacing=2.sp,color=accent)
                        if(product!=null) {
                            var dx by remember(product.id){mutableFloatStateOf(0f)}
                            var dy by remember(product.id){mutableFloatStateOf(0f)}
                            val x by animateFloatAsState(dx,spring(stiffness=Spring.StiffnessMedium),label="cardX")
                            val y by animateFloatAsState(dy,spring(stiffness=Spring.StiffnessMedium),label="cardY")
                            fun vote(v:Vote){session.voteFor(product.id,v);haptic.performHapticFeedback(HapticFeedbackType.LongPress);refresh();dx=0f;dy=0f}
                            Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer{translationX=x;translationY=y;rotationZ=x/35f}.clip(RoundedCornerShape(28.dp)).pointerInput(product.id){
                                detectDragGestures(onDragCancel={dx=0f;dy=0f},onDragEnd={when{
                                    dy < -120 && kotlin.math.abs(dy)>kotlin.math.abs(dx)->vote(Vote.LOVE)
                                    dx>120->vote(Vote.LIKE)
                                    dx < -120->vote(Vote.PASS)
                                    else->{dx=0f;dy=0f}
                                }}){change,amount->change.consume();dx+=amount.x;dy+=amount.y}
                            }) {
                                GarmentArt(product,Modifier.fillMaxSize())
                                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.86f)))).padding(18.dp)) {
                                    Text("STUDIO ILLUSTRATION",color=lime,fontSize=10.sp,letterSpacing=2.sp)
                                    Text(product.title,color=Color.White,fontSize=27.sp,fontFamily=FontFamily.Serif)
                                    Text("USD "+product.cents/100.0+" · sample price",color=Color.White)
                                }
                                if(kotlin.math.abs(dx)>45||dy < -45) Text(if(dy < -45 && kotlin.math.abs(dy)>kotlin.math.abs(dx)) "LOVE" else if(dx>0) "SAVE" else "PASS",color=lime,fontSize=28.sp,fontWeight=FontWeight.Bold,modifier=Modifier.align(Alignment.TopCenter).padding(20.dp).background(ink,RoundedCornerShape(12.dp)).padding(8.dp))
                            }
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                                TextButton(onClick={session.undo();refresh()},contentPadding=PaddingValues(4.dp)){Text("Undo")}
                                OutlinedButton(onClick={vote(Vote.PASS)},contentPadding=PaddingValues(horizontal=9.dp)){Text("Pass")}
                                Button(onClick={destination="Mirror"},contentPadding=PaddingValues(horizontal=10.dp)){Text("Try on")}
                                OutlinedButton(onClick={vote(Vote.LIKE)},contentPadding=PaddingValues(horizontal=9.dp)){Text("Save")}
                                TextButton(onClick={vote(Vote.LOVE)},contentPadding=PaddingValues(4.dp)){Text("Love")}
                            }
                        } else {
                            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                                Column(horizontalAlignment=Alignment.CenterHorizontally){Text("You're all caught up",fontSize=24.sp);Text("Change filters or undo a choice.");TextButton(onClick={session.undo();refresh()}){Text("Undo")}}
                            }
                        }
                        Text("Swipe card to rate · swipe or tap top tabs",fontSize=10.sp,color=fg)
                    }
                    "Stylist" -> {
                        Text("Your personal stylist",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        Text("Search the local sample edit. AI conversation is not connected yet.")
                        OutlinedTextField(query,{query=it},label={Text("Search product keywords")},modifier=Modifier.fillMaxWidth())
                        Button(onClick={destination="Discover"}){Text("Explore matches")}
                    }
                    "Mirror" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("Your smart mirror",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        Button(onClick={destination="You"}){Text("Set up body photo")}
                        listOf("AI photo try-on","Live AR","360° precision fitting").forEach { mode ->
                            Surface(shape=RoundedCornerShape(20.dp),color=panel,modifier=Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(20.dp)){Text(mode,fontSize=22.sp);Text("Coming later · engine not connected")}
                            }
                        }
                    }
                    "Closet" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Your collection",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        if(saved.isEmpty()) Text("Save a look to start your collection.")
                        saved.forEach { p -> Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            GarmentArt(p,Modifier.size(84.dp).clip(RoundedCornerShape(14.dp)))
                            Column{Text(p.title,fontSize=20.sp);Text("Sample · USD "+p.cents/100.0)}
                        } }
                    }
                    else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Make it yours",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        Text("01 / Full-body photo",fontWeight=FontWeight.Bold)
                        Text("Stand in even light with your whole body visible. The photo stays in this session.")
                        preview?.let{Image(it,"Selected body photo",Modifier.fillMaxWidth().height(220.dp),contentScale=ContentScale.Fit)}
                        if(photoError) Text("Unable to load photo on this device.")
                        Button(onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}){Text("Choose body photo")}
                        TextButton(onClick={photo=null;preview=null}){Text("Remove photo")}
                        Text("02 / Shopping preferences",fontWeight=FontWeight.Bold)
                        Text("Budget USD "+budget.toInt())
                        TextButton(onClick={filters=true}){Text("Edit filters")}
                        TextButton(onClick={session.reset();category=session.category;budget=session.budgetCents/100f;query="";photo=null;preview=null;refresh()}){Text("Reset preferences and photo")}
                        Text("Body measurements and appearance analysis are not connected yet.")
                    }
                }
            }
        }
        if(filters) ModalBottomSheet(onDismissRequest={filters=false}) {
            Column(Modifier.fillMaxWidth().padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Your budget",fontSize=28.sp,fontFamily=FontFamily.Serif)
                Text("Up to USD "+budget.toInt())
                Slider(value=budget.coerceIn(25f,250f),onValueChange={budget=it;session.updateBudget((it*100).toInt());refresh()},valueRange=25f..250f,steps=44)
                Button(onClick={filters=false},modifier=Modifier.fillMaxWidth()){Text("Done")}
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable private fun GarmentArt(product:Product, modifier:Modifier=Modifier) {
    val garment = when(product.id){"olive"->Color(0xFF66704D);"navy"->Color(0xFF293A50);"linen"->Color(0xFFE6DBBF);"sand"->Color(0xFFBCA27C);else->Color(0xFF415B47)}
    Canvas(modifier.background(Brush.verticalGradient(listOf(Color(0xFFE4DED1),Color(0xFF9C9B8C))))) {
        val w=size.width;val h=size.height
        val s=minOf(w,h)*0.83f;val ox=(w-s)/2;val oy=(h-s)/2
        val outline=Path()
        fun p(x:Float,y:Float)=outline.lineTo(ox+x*s,oy+y*s)
        if(product.id=="sand"){
            outline.moveTo(ox+.27f*s,oy+.12f*s);p(.73f,.12f);p(.76f,.91f);p(.54f,.91f);p(.50f,.42f);p(.46f,.91f);p(.24f,.91f);outline.close()
        }else{
            outline.moveTo(ox+.36f*s,oy+.13f*s);p(.18f,.21f);p(.04f,.61f);p(.20f,.67f);p(.27f,.43f);p(.27f,.88f);p(.73f,.88f);p(.73f,.43f);p(.80f,.67f);p(.96f,.61f);p(.82f,.21f);p(.64f,.13f);p(.50f,.24f);outline.close()
        }
        drawPath(outline,garment)
        drawPath(outline,Color.Black.copy(alpha=.25f),style=Stroke(width=s*.009f))
        if(product.id!="sand") drawLine(Color.Black.copy(alpha=.28f),androidx.compose.ui.geometry.Offset(ox+s*.50f,oy+s*.24f),androidx.compose.ui.geometry.Offset(ox+s*.50f,oy+s*.88f),strokeWidth=s*.009f)
    }
}
