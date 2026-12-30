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
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CancellationException
import mirror.Session
import mirror.StylistPlanner
import mirror.Vote
import mirror.Product
import mirror.TryOnQueue
import mirror.TryOnResult

private val ink = Color(0xFF19151F)
private val lime = Color(0xFFFF9AC4)
private val ivory = Color(0xFFFFF8FA)
private val feeds = listOf("For You", "Trending", "New", "Deals")
private val destinations = listOf("Discover", "Stylist", "Mirror", "Collection", "You")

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
    val accountToken=remember{mutableStateOf<String?>(null)}
    val favoriteSync=remember{GuestFavoriteSync(context.applicationContext)}
    val favoriteSyncScope=rememberCoroutineScope()
    LaunchedEffect(accountToken.value){favoriteSync.reset(accountToken.value)}
    val accountBusy=remember{mutableStateOf(false)}
    val accountMessage=remember{mutableStateOf("")}
    LaunchedEffect(Unit){
        while(true){
        if(!accountBusy.value && !swayAccessFresh(accountToken.value)){
        accountBusy.value=true
        accountMessage.value=""
        try{
            accountToken.value=withContext(Dispatchers.IO){
                val refresh=SwayCredentialVault.read(context) ?: return@withContext null
                val conn=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/refresh").openConnection() as java.net.HttpURLConnection
                try{
                    conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000;conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                    conn.outputStream.use{it.write(org.json.JSONObject().put("refresh_token",refresh).toString().toByteArray(Charsets.UTF_8))}
                    if(conn.responseCode==401){SwayCredentialVault.clear(context);return@withContext null}
                    if(conn.responseCode!=200)throw IllegalStateException()
                    val result=org.json.JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
                    SwayCredentialVault.save(context,result.getString("refresh_token"));result.getString("access_token")
                }finally{conn.disconnect()}
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){accountMessage.value="Session could not be restored. Retrying automatically."}finally{accountBusy.value=false}
        }
        kotlinx.coroutines.delay(60_000)
        }
    }

    var audience by remember { mutableStateOf(prefs.getString("shopping_audience","All") ?: "All") }
    fun setAudience(value:String){audience=value;prefs.edit().putString("shopping_audience",value).apply()}
    var welcome by remember { mutableStateOf(!prefs.getBoolean("welcome_seen_v1",false)) }
    fun dismissWelcome(){welcome=false;prefs.edit().putBoolean("welcome_seen_v1",true).apply()}
    val retailerFavorites=remember{mutableStateMapOf<String,GuestLook>()}
    var feed by remember { mutableStateOf("For You") }
    var light by remember { mutableStateOf(prefs.getBoolean("light", false)) }
    var category by remember { mutableStateOf(session.category) }
    var budget by remember { mutableFloatStateOf(session.budgetCents / 100f) }
    var query by remember { mutableStateOf("") }
    var stylistQuery by remember { mutableStateOf("") }
    var stylistKeywords by remember { mutableStateOf("") }
    var stylistColor by remember { mutableStateOf("") }
    var stylistReply by remember { mutableStateOf("") }
    var stylistLast by remember { mutableStateOf("") }
    val stylistPlanner=remember{StylistPlanner()}
    var stylistBudget by remember { mutableStateOf("150") }
    var discoverySeed by remember { mutableStateOf("") }
    var discoveryBudget by remember { mutableStateOf("") }
    var filters by remember { mutableStateOf(false) }
    var tryProduct by remember { mutableStateOf<Product?>(null) }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var photoError by remember { mutableStateOf(false) }
    var garmentUri by remember { mutableStateOf<Uri?>(null) }
    var garmentPreview by remember { mutableStateOf<ImageBitmap?>(null) }
    var garmentError by remember { mutableStateOf(false) }
    val queue = remember { TryOnQueue<ImageBitmap>() }
    var queueRevision by remember { mutableIntStateOf(0) }
    var selectedResult by remember { mutableStateOf<TryOnResult<ImageBitmap>?>(null) }
    var completedNotice by remember { mutableStateOf(false) }
    var generationError by remember { mutableStateOf<String?>(null) }
    fun clearResults() {
        queue.clear(); queueRevision++; selectedResult=null; completedNotice=false; generationError=null
    }
    val pendingJobs = remember(queueRevision) { queue.pending }
    val activeJob = remember(queueRevision) { queue.active }
    val history = remember(queueRevision) { queue.history }

    var consent by remember { mutableStateOf(false) }
    var betaToken by remember { mutableStateOf<String?>(null) }
    var tryCategory by remember { mutableStateOf("tops") }
    var photoType by remember { mutableStateOf("flat-lay") }
    var comparison by remember { mutableStateOf("After") }
    // Activity-composition lifetime only: navigation stays interactive; no claim of OS background execution.
    LaunchedEffect(Unit) {
        snapshotFlow { queueRevision }.collect {
            while (true) {
                val job = queue.startNext() ?: break
                queueRevision++
                var image: ImageBitmap? = null
                try {
                    val token = betaToken ?: getOrEnrollBetaSession(context).also { betaToken = it }
                    image = generateTryOn(job.person, job.garment, token, job.category, job.photoType)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    if (!queue.isDiscarded(job.id)) generationError = e.message ?: "Could not create a preview."
                } catch (e: Exception) {
                    if (!queue.isDiscarded(job.id)) generationError = "Cloud preview unavailable. Check your connection and try again later."
                } finally {
                    val rendered = queue.finish(job.id, image)
                    if (rendered != null) {
                        selectedResult = rendered
                        comparison = "After"
                        completedNotice = true
                    }
                    queueRevision++
                }
            }
        }
    }
    val garmentPicker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){if(it!=null && it!=garmentUri){garmentPreview=null;selectedResult=null;consent=false;garmentUri=it}}
    LaunchedEffect(garmentUri){
        garmentPreview=null;garmentError=false;selectedResult=null;consent=false
        val uri=garmentUri ?: return@LaunchedEffect
        val decoded=withContext(Dispatchers.IO){
            runCatching{
                if(Build.VERSION.SDK_INT>=28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)){decoder,info,_->
                    decoder.setTargetSampleSize(((maxOf(info.size.width,info.size.height)-1)/1200+1).coerceAtLeast(1))
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap() else null
            }.getOrNull()
        }
        garmentPreview=decoded;garmentError=decoded==null
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null && it != photo) { clearResults(); preview=null; consent=false; photo = it } }
    LaunchedEffect(photo) {
        val uri = photo ?: return@LaunchedEffect
        preview = null; photoError = false; clearResults(); consent=false
        val image = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.setTargetSampleSize(((maxOf(info.size.width, info.size.height)-1)/1200+1).coerceAtLeast(1))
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
    val panel = if (light) Color(0xFFFFFFFF) else Color(0xFF28212F)
    val fg = if (light) ink else ivory
    val accent = if (light) Color(0xFFAD235D) else lime
    val onAccent = if (light) Color.White else ink
    val muted = if(light) Color(0xFF685D6A) else Color(0xFFCDC1D0)
    val selection = if(light) Color(0xFFFCE0EB) else Color(0xFF543048)
    val scheme = if(light) lightColorScheme(primary=accent,onPrimary=onAccent,background=bg,onBackground=fg,surface=panel,onSurface=fg,onSurfaceVariant=muted,secondaryContainer=selection,onSecondaryContainer=fg,surfaceVariant=panel,outline=muted) else darkColorScheme(primary=accent,onPrimary=onAccent,background=bg,onBackground=fg,surface=panel,onSurface=fg,onSurfaceVariant=muted,secondaryContainer=selection,onSecondaryContainer=fg,surfaceVariant=panel,outline=muted)
    MaterialTheme(colorScheme=scheme, shapes=Shapes(small=RoundedCornerShape(12.dp),medium=RoundedCornerShape(20.dp),large=RoundedCornerShape(28.dp))) {
        if(welcome){
            var step by remember{mutableIntStateOf(0)}
            var chosen by remember{mutableStateOf(category)}
            var chosenBudget by remember{mutableStateOf(budget.coerceIn(25f,250f))}
            var practiced by remember{mutableStateOf("")}
            var practiceDrag by remember{mutableStateOf(0f)}
            androidx.compose.material3.AlertDialog(onDismissRequest={dismissWelcome()},title={Text(listOf("Find your kind of style","Make it yours","Swipe. Style. Repeat.")[step],fontFamily=FontFamily.Serif,fontSize=30.sp)},text={
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text("Step ${step+1} of 3",color=accent)
                    when(step){
                        0->{Text("Discover clothing, save favorites and build outfits.");Text("No account or body photo needed to browse.",color=muted)}
                        1->{Text("Shop for")
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("All","Men","Women").forEach{v->FilterChip(selected=audience==v,onClick={setAudience(v)},label={Text(v)})}}
                            Text("What would you like to explore?")
                            listOf("All","Jackets","Shirts","Pants").chunked(2).forEach{pair->Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){pair.forEach{c->FilterChip(selected=chosen==c,onClick={chosen=c},label={Text(c)})}}}
                            Text("Preferred budget: $"+chosenBudget.toInt())
                            Slider(value=chosenBudget,onValueChange={chosenBudget=it},valueRange=25f..250f,steps=44)
                            Text("You can change these anytime.",color=muted)}
                        else->{Text("Practice on a sample jacket")
                            Surface(color=panel,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().pointerInput(Unit){
                                detectHorizontalDragGestures(onDragStart={practiceDrag=0f},onDragCancel={practiceDrag=0f},onDragEnd={if(kotlin.math.abs(practiceDrag)>=size.width*0.65f){practiced=if(practiceDrag>0)"Saved" else "Passed";haptic.performHapticFeedback(HapticFeedbackType.LongPress)};practiceDrag=0f}){change,amount->change.consume();practiceDrag+=amount}
                            }){Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                SwayIcon("spark",accent,Modifier.size(48.dp))
                                Text("Classic jacket")
                                Text(if(practiceDrag>20f)"♡ SAVE" else if(practiceDrag< -20f)"× PASS" else practiced.ifEmpty{"Swipe this card"},color=accent,fontSize=20.sp)
                                Text("Practice only · no changes to your collection",color=muted)
                            }}
                            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){OutlinedButton(onClick={practiced="Passed"}){Text("× Pass")};Button(onClick={practiced="Saved"}){Text("♡ Save")}}
                            Text("Swipe left to pass, right to save. Try-on is optional.",color=muted)}
                    }
                }
            },confirmButton={Button(onClick={if(step<2)step++ else{category=chosen;budget=chosenBudget;session.updateCategory(chosen);session.updateBudget((chosenBudget*100).toInt());refresh();dismissWelcome()}}){Text(if(step==2)"Explore my style" else "Continue")}},dismissButton={Row{if(step>0)TextButton(onClick={step--}){Text("Back")};TextButton(onClick={dismissWelcome()}){Text("Skip")}}})
        }
        Scaffold(containerColor=bg, bottomBar={
            NavigationBar(containerColor=panel,contentColor=fg,tonalElevation=0.dp) {
                destinations.forEachIndexed { i,name ->
                    val chosen=destination==name || (name=="Discover" && destination in listOf("Retailers","Samples"))
                    NavigationBarItem(selected=chosen,onClick={destination=name},
                        icon={SwayIcon(listOf("discover","spark","mirror","heart","person")[i],if(chosen) fg else muted,Modifier.size(24.dp))},
                        label={Text(name,maxLines=1)},alwaysShowLabel=true,
                        colors=NavigationBarItemDefaults.colors(selectedIconColor=fg,selectedTextColor=fg,indicatorColor=selection,unselectedIconColor=muted,unselectedTextColor=muted))
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("sway.",fontSize=32.sp,fontWeight=FontWeight.Bold,color=accent)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick={light=!light;prefs.edit().putBoolean("light",light).apply()}) { SwayIcon(if(light) "moon" else "sun",accent,Modifier.size(24.dp),if(light) "Dark theme" else "Light theme") }
                    TextButton(onClick={destination="Collection"}) { SwayIcon("heart",accent,Modifier.size(20.dp)); Spacer(Modifier.width(4.dp)); Text(retailerFavorites.size.toString()) }
                }
                if (activeJob != null || pendingJobs.isNotEmpty() || completedNotice || generationError != null) {
                    Surface(shape=RoundedCornerShape(14.dp), color=panel, modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal=12.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text(when {
                                activeJob != null || pendingJobs.isNotEmpty() -> "Creating looks · ${pendingJobs.size} waiting"
                                generationError != null -> "A preview needs attention"
                                else -> "Your new look is ready"
                            },Modifier.weight(1f),fontSize=13.sp)
                            TextButton(onClick={destination="Mirror";completedNotice=false}){Text("View")}
                            if(generationError!=null) TextButton(onClick={generationError=null}){Text("Dismiss")}
                        }
                    }
                }
                when(destination) {
                    "Retailers" -> LiveRetailerDiscover(onClose={destination="Discover"})
                    "Discover" -> GuestDiscover(initialQuery=discoverySeed,initialBudget=discoveryBudget,onSamples={destination="Samples"},preferredAudience=audience,preferredCategory=category,preferredBudgetCents=(budget*100).toInt(),saved=retailerFavorites,accountAccess=accountToken.value,favoriteSync=favoriteSync,favoriteSyncScope=favoriteSyncScope,samplePhoto=preview,onSamplePhoto={clearResults();preview=it;photo=null;photoError=false;consent=false})
                    "Samples" -> {
                        TextButton(onClick={destination="Discover"}){Text("Back to live discovery")}
                        if(tryOnEnabled) FilledTonalButton(onClick={destination="Retailers"},modifier=Modifier.fillMaxWidth()){Text("Developer try-on tools",Modifier.weight(1f)); Text("→")}
                        SecondaryTabRow(selectedTabIndex=feeds.indexOf(feed),containerColor=bg,contentColor=accent,divider={},modifier=Modifier.pointerInput(feed){
                            var drag=0f
                            detectHorizontalDragGestures(onDragStart={drag=0f},onDragEnd={
                                if(kotlin.math.abs(drag)>70) feed=feeds[(feeds.indexOf(feed)+if(drag<0) 1 else -1).coerceIn(0,feeds.lastIndex)]
                            }) { change,amount -> change.consume();drag+=amount }
                        }) { feeds.forEach { name -> Tab(selected=feed==name,onClick={feed=name},text={Text(name,fontSize=13.sp,fontWeight=if(feed==name) FontWeight.SemiBold else FontWeight.Normal,maxLines=1)}) } }
                        TextField(query,{query=it},modifier=Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(28.dp),colors=TextFieldDefaults.colors(focusedContainerColor=panel,unfocusedContainerColor=panel,focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent),placeholder={Text("Find your next look")},leadingIcon={SwayIcon("spark",accent,Modifier.size(22.dp))},trailingIcon={IconButton(onClick={filters=true}){SwayIcon("filter",accent,Modifier.size(22.dp),"Filters")}})
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            listOf("All","Jackets","Shirts","Pants").forEach { c -> FilterChip(selected=category==c,onClick={category=c;session.updateCategory(c);refresh()},label={Text(c)},shape=RoundedCornerShape(24.dp),border=null,colors=FilterChipDefaults.filterChipColors(containerColor=panel,selectedContainerColor=selection,selectedLabelColor=fg)) }
                        }
                        Text(if(feed=="For You") "Sample collection" else "Sample sort · not live",style=MaterialTheme.typography.labelMedium,color=muted)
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
                                    Text("Illustration",color=lime,style=MaterialTheme.typography.labelMedium)
                                    Text(product.title,color=Color.White,fontSize=27.sp,fontFamily=FontFamily.Serif)
                                    Text("USD "+product.cents/100.0+" · sample price",color=Color.White)
                                }
                                if(kotlin.math.abs(dx)>45||dy < -45) Text(if(dy < -45 && kotlin.math.abs(dy)>kotlin.math.abs(dx)) "LOVE" else if(dx>0) "SAVE" else "PASS",color=lime,fontSize=28.sp,fontWeight=FontWeight.Bold,modifier=Modifier.align(Alignment.TopCenter).padding(20.dp).background(ink,RoundedCornerShape(12.dp)).padding(8.dp))
                            }
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                                SwayAction("undo","Undo",fg,panel){session.undo();refresh()}
                                SwayAction("close","Pass",Color(0xFFF1A6A2),panel){vote(Vote.PASS)}
                                SwayAction("mirror","Try on",onAccent,accent,60){tryProduct=product;destination="Mirror"}
                                SwayAction("heart","Save",accent,panel){vote(Vote.LIKE)}
                                SwayAction("star","Love",if(light) Color(0xFF826020) else Color(0xFFE9CC83),panel){vote(Vote.LOVE)}
                            }
                        } else {
                            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                                Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){SwayIcon("spark",accent,Modifier.size(38.dp));Text("You're all caught up",fontSize=24.sp,fontFamily=FontFamily.Serif);Text("Try another category or undo a choice.",color=muted);FilledTonalButton(onClick={category="All";session.updateCategory(category);query="";feed="For You";refresh()}){Text("Clear category and search")};TextButton(onClick={session.undo();refresh()}){Text("Undo last choice")}}
                            }
                        }
                        Text("← Pass     ↑ Love     Save →",fontSize=10.sp,color=fg,modifier=Modifier.align(Alignment.CenterHorizontally))
                    }
                    "Stylist" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Your personal stylist",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        Text("Describe an occasion, garment, color or price.")
                        if(stylistLast.isNotEmpty()){Text("You: "+stylistLast);Text(stylistReply);Text("Search: "+stylistKeywords+" · "+stylistColor+" · USD "+stylistBudget+" per item")}
                        listOf("Office outfit under $100","Weekend casual","Something cheaper","Try navy").forEach{suggestion->TextButton(onClick={stylistQuery=suggestion}){Text(suggestion)}}
                        OutlinedTextField(stylistQuery,{stylistQuery=it.take(300)},label={Text("Ask your stylist")},modifier=Modifier.fillMaxWidth())
                        Button(enabled=stylistQuery.isNotBlank(),onClick={
                            val plan=stylistPlanner.interpret(stylistQuery,stylistKeywords,stylistBudget.toIntOrNull() ?: 150,stylistColor)
                            stylistLast=stylistQuery;stylistQuery="";stylistKeywords=plan.keywords;stylistBudget=plan.budget.toString();stylistColor=plan.color;stylistReply=plan.suggestion
                        }){Text("Send")}
                        Button(enabled=stylistKeywords.isNotBlank(),onClick={discoverySeed=listOf(stylistColor,stylistKeywords).filter{it.isNotBlank()}.joinToString(" ");discoveryBudget=stylistBudget;destination="Discover"}){Text("Shop matching pieces")}
                        TextButton(onClick={stylistQuery="";stylistLast="";stylistKeywords="";stylistColor="";stylistReply="";stylistBudget="150"}){Text("Start over")}
                        Text("On-device guided stylist · Suggestions are not generated by an AI model.",style=MaterialTheme.typography.bodySmall)
                    }
                    
                    "Mirror" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("Your fitting room",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        Text("See a new look before you shop.",color=muted)
                        Text("Sample preview · Beta",style=MaterialTheme.typography.labelMedium,color=accent)
                        tryProduct?.let { p ->
                            Text("Selected look · upload its product photo below",fontWeight=FontWeight.Bold)
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){GarmentArt(p,Modifier.size(88.dp).clip(RoundedCornerShape(16.dp)));Text(p.title,fontSize=20.sp)}
                            TextButton(onClick={tryProduct=null;destination="Discover"}){Text("Change look")}
                        }
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            listOf(true,false).forEach { personSlot ->
                                val bitmap=if(personSlot)preview else garmentPreview
                                Surface(shape=RoundedCornerShape(22.dp),color=panel,modifier=Modifier.weight(1f).clickable{
                                    if(personSlot)picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    else garmentPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }){
                                    Column(Modifier.padding(10.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                                        Box(Modifier.fillMaxWidth().aspectRatio(3f/4f).clip(RoundedCornerShape(14.dp)).background(bg),contentAlignment=Alignment.Center){
                                            if(bitmap!=null)Image(bitmap,if(personSlot)"Person sample" else "Garment sample",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                            else Text("+",fontSize=42.sp,color=accent)
                                        }
                                        Text(if(personSlot)"Person photo" else "Garment photo",fontWeight=FontWeight.Bold)
                                        Text(if(bitmap==null)"Tap to add" else "Tap to replace",style=MaterialTheme.typography.labelSmall,color=muted)
                                    }
                                }
                            }
                        }
                        if(photoError||garmentError)Text("Unable to load a photo. Please choose another.")
                        if(tryOnEnabled){
                            Text("Garment type",fontWeight=FontWeight.Medium)
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                listOf("tops" to "Top","bottoms" to "Pants","one-pieces" to "Dress").forEach { (value,label) ->
                                    FilterChip(selected=tryCategory==value,onClick={tryCategory=value;selectedResult=null;consent=false},label={Text(label)})
                                }
                            }
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                listOf("flat-lay" to "Product photo","model" to "On a model").forEach { (value,label) ->
                                    FilterChip(selected=photoType==value,onClick={photoType=value;selectedResult=null;consent=false},label={Text(label)})
                                }
                            }
                            Text("Ready to try?",fontWeight=FontWeight.Bold)
                            Text("Use only non-sensitive sample images. Photos are sent to Hugging Face.",style=MaterialTheme.typography.bodySmall)
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Checkbox(checked=consent,onCheckedChange={consent=it})
                                Text("I have permission to use these sample photos and send them to the cloud AI provider.",style=MaterialTheme.typography.bodySmall)
                            }
                            Button(enabled=preview!=null&&garmentPreview!=null&&consent,onClick={
                                val person=preview ?: return@Button
                                val garment=garmentPreview ?: return@Button
                                val job=queue.newRequest(person,garment,tryCategory,photoType)
                                generationError=null
                                val cached=queue.cached(job)
                                when {
                                    cached != null -> { selectedResult=cached;comparison="After" }
                                    queue.contains(job) -> generationError="This exact look is already in your queue."
                                    queue.enqueue(job) -> { queueRevision++;selectedResult=null }
                                    else -> generationError="Three looks are already in progress. Wait for one to finish."
                                }
                                consent=false
                            },modifier=Modifier.fillMaxWidth()){Text("Try on")}
                            if(activeJob!=null || pendingJobs.isNotEmpty()){
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("Keep browsing while your looks generate. Keep SWAY open.")
                                pendingJobs.forEachIndexed { index, job ->
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Text("Waiting ${index+1} · ${job.category}",Modifier.weight(1f))
                                        TextButton(onClick={queue.removePending(job.id);queueRevision++}){Text("Remove")}
                                    }
                                }
                            }
                            generationError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                            selectedResult?.let{result ->
                                Text("AI appearance preview",fontWeight=FontWeight.Bold)
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    Image(result.request.garment,"Garment used for this preview",Modifier.size(56.dp),contentScale=ContentScale.Fit)
                                    Text("Garment used for this preview",fontSize=12.sp)
                                }
                                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    listOf("Before","After","Compare").forEach { mode ->
                                        FilterChip(selected=comparison==mode,onClick={comparison=mode},label={Text(mode)})
                                    }
                                }
                                if(comparison=="Compare") TryOnComparison(result)
                                else Image(if(comparison=="Before") result.request.person else result.image,comparison,Modifier.fillMaxWidth().height(360.dp),contentScale=ContentScale.Fit)
                                Text("AI appearance preview, not measured fit. Check your skin tone, face and garment details against the original.")
                            }
                            if(history.isNotEmpty()){
                                Text("Recent looks · this session",fontWeight=FontWeight.Bold)
                                history.forEach { item ->
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                        Image(item.image,"Generated look",Modifier.size(76.dp).clip(RoundedCornerShape(12.dp)),contentScale=ContentScale.Fit)
                                        Text(item.request.category.replaceFirstChar{it.uppercase()},Modifier.weight(1f))
                                        TextButton(onClick={selectedResult=item;comparison="After"}){Text("View")}
                                        TextButton(onClick={queue.removeResult(item.request.id);if(selectedResult?.request?.id==item.request.id)selectedResult=null;queueRevision++}){Text("Delete")}
                                    }
                                }
                            }
                            TextButton(onClick={clearResults();photo=null;preview=null;garmentUri=null;garmentPreview=null;consent=false;generationError=null}){Text("Clear images and results")}
                            if(activeJob!=null) Text("Clearing discards local results and cancels waiting looks. An already sent request may still finish and count toward your allowance.",fontSize=12.sp)
                        }else Text("AI generation is available only in the development build.")
                    }
                    "Collection" -> GuestDiscover(onSamples={destination="Samples"},preferredCategory=category,preferredBudgetCents=(budget*100).toInt(),saved=retailerFavorites,collectionOnly=true,accountAccess=accountToken.value,favoriteSync=favoriteSync,favoriteSyncScope=favoriteSyncScope,onExplore={destination="Discover"},samplePhoto=preview,onSamplePhoto={clearResults();preview=it;photo=null;photoError=false;consent=false})
                    "Sample collection" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Your collection",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        if(history.isNotEmpty()) TextButton(onClick={destination="Mirror";selectedResult=history.first();comparison="After"}){Text("View ${history.size} recent try-ons")}
                        if(saved.isEmpty()) Text("Save a look to start your collection.")
                        saved.forEach { p -> Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            GarmentArt(p,Modifier.size(84.dp).clip(RoundedCornerShape(14.dp)))
                            Column{Text(p.title,fontSize=20.sp);Text("Sample · USD "+p.cents/100.0)}
                        } }
                    }
                    else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text("Make it yours",fontSize=30.sp,fontFamily=FontFamily.Serif)
                        SwayEmailAccount(accountToken,accountBusy,accountMessage,audience,::setAudience)
                        Text("No account required. Shopping preferences stay on this device unless you choose to sync.",style=MaterialTheme.typography.bodyMedium)
                        Text("Shopping preference")
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("All","Men","Women").forEach{v->FilterChip(selected=audience==v,onClick={setAudience(v)},label={Text(v)})}}
                        Text("01 / Full-body photo",fontWeight=FontWeight.Bold)
                        Text("Stand in even light with your whole body visible. The photo stays in this session.")
                        preview?.let{Image(it,"Selected body photo",Modifier.fillMaxWidth().height(220.dp),contentScale=ContentScale.Fit)}
                        if(photoError) Text("Unable to load photo on this device.")
                        Button(onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}){Text("Choose body photo")}
                        TextButton(onClick={clearResults();consent=false;photo=null;preview=null}){Text("Remove photo")}
                        Text("02 / Shopping preferences",fontWeight=FontWeight.Bold)
                        Text("Budget USD "+budget.toInt())
                        TextButton(onClick={filters=true}){Text("Edit filters")}
                        TextButton(onClick={session.reset();category=session.category;budget=session.budgetCents/100f;query="";clearResults();consent=false;photo=null;preview=null;refresh()}){Text("Reset preferences and photo")}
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

@Composable private fun TryOnComparison(result: TryOnResult<ImageBitmap>) {
    var reveal by remember(result.request.id) { mutableFloatStateOf(.5f) }
    val panelColor=MaterialTheme.colorScheme.surface
    Box(Modifier.fillMaxWidth().height(360.dp).background(panelColor)){
        Image(result.image,"After: AI generated outfit",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        Image(result.request.person,"Before: original sample",Modifier.fillMaxSize().drawWithContent {
            clipRect(right=size.width*reveal){drawRect(panelColor);this@drawWithContent.drawContent()}
        },contentScale=ContentScale.Fit)
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("After");Text("Before")}
    Slider(value=reveal,onValueChange={reveal=it},modifier=Modifier.semantics{contentDescription="Reveal original image"})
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

@Composable private fun SwayAction(icon:String,label:String,tint:Color,fill:Color,diameter:Int=48,onClick:()->Unit) {
    val interaction=remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if(pressed) .90f else 1f,spring(),label="action")
    Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Box(Modifier.size(diameter.dp).graphicsLayer{scaleX=scale;scaleY=scale}.clip(androidx.compose.foundation.shape.CircleShape).background(fill).clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick).semantics{contentDescription=label},contentAlignment=Alignment.Center) {
            SwayIcon(icon,tint,Modifier.size(25.dp))
        }
        Text(label,fontSize=10.sp,color=MaterialTheme.colorScheme.onSurface)
    }
}

@Composable private fun SwayIcon(name:String,color:Color,modifier:Modifier=Modifier,label:String?=null) {
    Canvas(if(label==null) modifier else modifier.semantics{contentDescription=label}) {
        val w=size.width;val h=size.height;val sw=minOf(w,h)*.075f
        fun pt(x:Float,y:Float)=Offset(x*w,y*h)
        fun line(x:Float,y:Float,a:Float,b:Float)=drawLine(color,pt(x,y),pt(a,b),strokeWidth=sw,cap=StrokeCap.Round)
        fun path(coords:List<Pair<Float,Float>>,closed:Boolean=false){
            val p=Path();coords.forEachIndexed{i,v->if(i==0)p.moveTo(v.first*w,v.second*h)else p.lineTo(v.first*w,v.second*h)};if(closed)p.close();drawPath(p,color,style=Stroke(sw,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
        when(name){
            "discover"->{drawRoundRect(color,topLeft=pt(.22f,.14f),size=Size(w*.64f,h*.65f),cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*.08f),style=Stroke(sw));line(.10f,.30f,.10f,.90f);line(.10f,.90f,.70f,.90f)}
            "spark"->path(listOf(.5f to .06f,.62f to .38f,.94f to .5f,.62f to .62f,.5f to .94f,.38f to .62f,.06f to .5f,.38f to .38f),true)
            "mirror"->{path(listOf(.34f to .12f,.12f to .12f,.12f to .34f));path(listOf(.66f to .12f,.88f to .12f,.88f to .34f));path(listOf(.12f to .66f,.12f to .88f,.34f to .88f));path(listOf(.88f to .66f,.88f to .88f,.66f to .88f));drawCircle(color,w*.17f,pt(.5f,.43f),style=Stroke(sw));drawArc(color,195f,150f,false,pt(.31f,.61f),Size(w*.38f,h*.26f),style=Stroke(sw))}
            "heart"->{val p=Path();p.moveTo(.5f*w,.87f*h);p.cubicTo(.42f*w,.76f*h,.06f*w,.53f*h,.09f*w,.31f*h);p.cubicTo(.12f*w,.08f*h,.37f*w,.08f*h,.5f*w,.31f*h);p.cubicTo(.63f*w,.08f*h,.88f*w,.08f*h,.91f*w,.31f*h);p.cubicTo(.94f*w,.53f*h,.58f*w,.76f*h,.5f*w,.87f*h);drawPath(p,color,style=Stroke(sw,join=StrokeJoin.Round))}
            "person"->{drawCircle(color,w*.17f,pt(.5f,.29f),style=Stroke(sw));drawArc(color,180f,180f,false,pt(.14f,.53f),Size(w*.72f,h*.66f),style=Stroke(sw))}
            "close"->{line(.22f,.22f,.78f,.78f);line(.78f,.22f,.22f,.78f)}
            "undo"->{path(listOf(.36f to .19f,.14f to .42f,.36f to .64f));val p=Path();p.moveTo(w*.14f,h*.42f);p.lineTo(w*.59f,h*.42f);p.cubicTo(w*.95f,h*.42f,w*.95f,h*.85f,w*.55f,h*.85f);drawPath(p,color,style=Stroke(sw,cap=StrokeCap.Round))}
            "star"->{val points=(0..9).map{i->val a=-Math.PI/2+i*Math.PI/5;val radius=if(i%2==0).43 else .19;(.5+radius*kotlin.math.cos(a)).toFloat() to (.5+radius*kotlin.math.sin(a)).toFloat()};path(points,true)}
            "filter"->{line(.12f,.25f,.88f,.25f);line(.12f,.5f,.88f,.5f);line(.12f,.75f,.88f,.75f);drawCircle(color,w*.09f,pt(.33f,.25f));drawCircle(color,w*.09f,pt(.67f,.5f));drawCircle(color,w*.09f,pt(.42f,.75f))}
            "sun"->{drawCircle(color,w*.20f,pt(.5f,.5f),style=Stroke(sw));for(i in 0..7){val a=i*Math.PI/4;val x=kotlin.math.cos(a).toFloat();val y=kotlin.math.sin(a).toFloat();line(.5f+x*.32f,.5f+y*.32f,.5f+x*.44f,.5f+y*.44f)}}
            "moon"->{val p=Path();p.moveTo(w*.63f,h*.12f);p.cubicTo(w*.08f,h*.10f,w*.04f,h*.85f,w*.55f,h*.89f);p.cubicTo(w*.75f,h*.91f,w*.88f,h*.79f,w*.92f,h*.62f);p.cubicTo(w*.49f,h*.76f,w*.31f,h*.39f,w*.63f,h*.12f);drawPath(p,color,style=Stroke(sw))}
        }
    }
}



@Composable private fun SwayEmailAccount(accountToken:MutableState<String?>,accountBusy:MutableState<Boolean>,accountMessage:MutableState<String>,audience:String,onAudience:(String)->Unit){
    val context=LocalContext.current
    var email by remember{mutableStateOf("")}
    var code by remember{mutableStateOf("")}
    var sent by remember{mutableStateOf(false)}
    var confirmDeletion by remember{mutableStateOf(false)}
    var busy by accountBusy
    var token by accountToken
    var message by accountMessage
    val scope=rememberCoroutineScope()
    var cloudRevision by remember(token){mutableStateOf<Int?>(null)}
    var cloudAudience by remember(token){mutableStateOf<String?>(null)}
    fun syncPreferences(upload:Boolean){
        val access=token?:return
        val revision=cloudRevision
        if(busy || (upload && revision==null))return
        busy=true;message=""
        scope.launch{
            try{
                val result=withContext(Dispatchers.IO){
                    val conn=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/preferences").openConnection() as java.net.HttpURLConnection
                    try{
                        conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
                        conn.setRequestProperty("Authorization","Bearer "+access)
                        if(upload){
                            conn.requestMethod="PUT";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                            conn.outputStream.use{it.write(org.json.JSONObject().put("audience",audience).put("revision",revision).toString().toByteArray(Charsets.UTF_8))}
                        }
                        val status=conn.responseCode
                        require(status==200 || status==409)
                        val data=org.json.JSONObject((if(status==409)conn.errorStream else conn.inputStream).bufferedReader().use{it.readText()})
                        status to data
                    }finally{conn.disconnect()}
                }
                if(token!=access)return@launch
                val next=result.second.getInt("revision")
                val remote=if(result.second.isNull("audience"))null else result.second.getString("audience")
                require(next>=0 && (remote in listOf("All","Men","Women") || (next==0 && remote==null)))
                cloudRevision=next;cloudAudience=remote
                message=if(result.first==409)"Cloud preferences changed. Review both choices before saving again." else if(upload)"Cloud preference saved." else "Cloud preference loaded."
            }catch(e:CancellationException){throw e}catch(e:Exception){cloudRevision=null;cloudAudience=null;message="Cloud sync unavailable. Local preferences are unchanged."}finally{busy=false}
        }
    }
    fun submit(){
        if(busy)return
        busy=true;message=""
        scope.launch{
            try{
                val verify=sent
                val payload=org.json.JSONObject().put("email",email.trim())
                if(verify)payload.put("code",code)
                val response=withContext(Dispatchers.IO){
                    val url=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/email/"+if(verify)"verify" else "start")
                    val conn=url.openConnection() as java.net.HttpURLConnection
                    try{
                        conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
                        conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                        conn.outputStream.use{it.write(payload.toString().toByteArray(Charsets.UTF_8))}
                        if(conn.responseCode!=200)throw IllegalStateException("Account service unavailable or code invalid.")
                        org.json.JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
                    }finally{conn.disconnect()}
                }
                if(verify){withContext(Dispatchers.IO){SwayCredentialVault.save(context,response.getString("refresh_token"))};token=response.getString("access_token");code=""}else sent=true
            }catch(e:CancellationException){throw e}catch(e:Exception){message="Unable to complete sign-in. Please try again later."}finally{busy=false}
        }
    }
    fun googleSignIn(){
        if(busy || BuildConfig.GOOGLE_WEB_CLIENT_ID.isBlank())return
        busy=true;message=""
        scope.launch{
            try{
                val random=ByteArray(32).also{java.security.SecureRandom().nextBytes(it)}
                val nonce=android.util.Base64.encodeToString(random,android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
                val hashed=java.security.MessageDigest.getInstance("SHA-256").digest(nonce.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
                val option=com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).setNonce(hashed).build()
                val request=androidx.credentials.GetCredentialRequest.Builder().addCredentialOption(option).build()
                val credential=androidx.credentials.CredentialManager.create(context).getCredential(context,request).credential
                require(credential is androidx.credentials.CustomCredential && credential.type==com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                val idToken=com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.createFrom(credential.data).idToken
                val response=withContext(Dispatchers.IO){
                    val conn=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/google").openConnection() as java.net.HttpURLConnection
                    try{
                        conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
                        conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                        val payload=org.json.JSONObject().put("id_token",idToken).put("nonce",nonce)
                        conn.outputStream.use{it.write(payload.toString().toByteArray(Charsets.UTF_8))}
                        if(conn.responseCode!=200)throw IllegalStateException()
                        val result=org.json.JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
                        val access=result.getString("access_token")
                        require(access.isNotBlank())
                        SwayCredentialVault.save(context,result.getString("refresh_token"))
                        access
                    }finally{conn.disconnect()}
                }
                token=response;sent=false;email="";code=""
            }catch(e:CancellationException){throw e}
            catch(e:androidx.credentials.exceptions.GetCredentialCancellationException){message=""}
            catch(e:Exception){message="Google sign-in could not be completed. Try again or continue with email."}
            finally{busy=false}
        }
    }
    Text(if(token==null)"Account · Guest" else "Account · Signed in",fontWeight=FontWeight.Bold)
    if(token!=null){
        Text("Optional cloud shopping preference")
        Text("Cloud: "+(cloudAudience?:if(cloudRevision==0)"Not set" else "Not loaded")+" · Device: "+audience)
        TextButton(onClick={syncPreferences(false)},enabled=!busy){Text("Check cloud preference")}
        TextButton(onClick={cloudAudience?.let(onAudience)},enabled=!busy && cloudAudience!=null){Text("Use cloud preference")}
        TextButton(onClick={syncPreferences(true)},enabled=!busy && cloudRevision!=null){Text("Save device preference to cloud")}
        if(BuildConfig.ACCOUNT_DELETION_ENABLED){
            TextButton(enabled=!busy,onClick={confirmDeletion=true}){Text("Delete account",color=MaterialTheme.colorScheme.error)}
            if(confirmDeletion)AlertDialog(onDismissRequest={confirmDeletion=false},title={Text("Permanently delete account?")},text={Text("Your account will be deleted. Local shopping preferences remain on this device. This cannot be undone.")},dismissButton={TextButton(onClick={confirmDeletion=false}){Text("Cancel")}},confirmButton={TextButton(onClick={
                confirmDeletion=false
                val access=token ?: return@TextButton
                if(busy)return@TextButton
                busy=true;message=""
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            val conn=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/delete").openConnection() as java.net.HttpURLConnection
                            try{
                                conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
                                conn.requestMethod="POST";conn.doOutput=true
                                conn.setRequestProperty("Authorization","Bearer "+access)
                                conn.setRequestProperty("Content-Type","application/json")
                                conn.outputStream.use{it.write(org.json.JSONObject().put("confirm","DELETE").toString().toByteArray(Charsets.UTF_8))}
                                when(conn.responseCode){
                                    403->throw SecurityException("reauth")
                                    409->throw UnsupportedOperationException("assisted")
                                    429->throw IllegalStateException("rate")
                                    200->Unit
                                    else->throw IllegalStateException("unknown")
                                }
                                require(org.json.JSONObject(conn.inputStream.bufferedReader().use{it.readText()}).optString("status")=="deleted")
                            }finally{conn.disconnect()}
                        }
                        token=null;sent=false;email="";code=""
                        withContext(Dispatchers.IO){SwayCredentialVault.clear(context)}
                        message="Account deleted."
                    }catch(e:CancellationException){throw e}catch(e:SecurityException){message="Sign out, sign in again to the same account, then retry deletion within five minutes."}catch(e:UnsupportedOperationException){message="This account requires assisted deletion. Please contact support."}catch(e:Exception){message=if(e.message=="rate")"Please wait before retrying deletion." else "Deletion or local cleanup could not be confirmed. Please contact support."}finally{busy=false}
                }
            }){Text("Delete permanently",color=MaterialTheme.colorScheme.error)}})
        }
        TextButton(enabled=!busy,onClick={
            val access=token ?: return@TextButton
            busy=true;message=""
            scope.launch{
                try{
                    withContext(Dispatchers.IO){
                        val conn=java.net.URL("https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/logout").openConnection() as java.net.HttpURLConnection
                        try{
                            conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=15000
                            conn.requestMethod="POST";conn.setRequestProperty("Authorization","Bearer "+access)
                            if(conn.responseCode!=200)throw IllegalStateException()
                            SwayCredentialVault.clear(context)
                        }finally{conn.disconnect()}
                    }
                    token=null;sent=false;email="";code=""
                }catch(e:CancellationException){throw e}catch(e:Exception){message="Sign-out could not be confirmed. Try again or clear this device."}finally{busy=false}
            }
        }){Text("Sign out")}
        TextButton(enabled=!busy,onClick={scope.launch{busy=true;try{withContext(Dispatchers.IO){SwayCredentialVault.clear(context)};token=null;sent=false;email="";code="";message=""}catch(e:CancellationException){throw e}catch(e:Exception){message="Unable to clear session."}finally{busy=false}}}){Text("Clear this device only")}
        if(message.isNotEmpty())Text(message)
    }
    else{
        if(BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()&&!sent)OutlinedButton(enabled=!busy,onClick={googleSignIn()},modifier=Modifier.fillMaxWidth()){Text("Continue with Google")}
        OutlinedTextField(value=email,onValueChange={email=it.take(254)},label={Text("Email address")},singleLine=true,enabled=!sent&&!busy,modifier=Modifier.fillMaxWidth())
        if(sent)OutlinedTextField(value=code,onValueChange={code=it.filter{c->c in '0'..'9'}.take(6)},label={Text("Verification code")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
        Button(onClick={submit()},enabled=!busy&&email.contains("@")&&(!sent||code.length==6)){Text(if(busy)"Please wait…" else if(sent)"Verify code" else "Continue with email")}
        if(sent)TextButton(enabled=!busy,onClick={sent=false;code="";message=""}){Text("Change email or request new code")}
        if(message.isNotEmpty())Text(message)
    }
}

 // Refresh credentials are encrypted with a non-exportable Android Keystore key.
private object SwayCredentialVault {
    private const val alias="sway.account.refresh.v1"
    private fun key():javax.crypto.SecretKey {
        val store=java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(alias,null) as? javax.crypto.SecretKey)?.let{return it}
        val generator=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(alias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build())
        return generator.generateKey()
    }
    private fun file(context:Context)=java.io.File(context.noBackupFilesDir,"sway-account-refresh")
    @Synchronized fun save(context:Context,token:String){
        require(token.isNotBlank()&&token.length<=1024)
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,key())
        val encrypted=cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val target=android.util.AtomicFile(file(context))
        val stream=target.startWrite()
        try{stream.write(cipher.iv+encrypted);target.finishWrite(stream)}catch(e:Exception){target.failWrite(stream);throw e}
    }
    @Synchronized fun read(context:Context):String?{
        val target=android.util.AtomicFile(file(context))
        if(!target.baseFile.exists())return null
        val bytes=target.readFully()
        require(bytes.size in 29..2048)
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,key(),javax.crypto.spec.GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        return cipher.doFinal(bytes.copyOfRange(12,bytes.size)).toString(Charsets.UTF_8)
    }
    @Synchronized fun clear(context:Context){android.util.AtomicFile(file(context)).delete()}
}

 // Unverified JWT expiry is only a refresh hint; the server remains the authorization boundary.
private fun swayAccessFresh(token:String?):Boolean=try{
    val payload=token?.split('.')?.getOrNull(1) ?: ""
    val bytes=android.util.Base64.decode(payload,android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    val expiry=org.json.JSONObject(String(bytes,Charsets.UTF_8)).getLong("exp")
    expiry>System.currentTimeMillis()/1000+60
}catch(_:Exception){false}
