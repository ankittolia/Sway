@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package mirror.android

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.*
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Currency

private const val guestOrigin = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev"
private val guestCategories = listOf("all","jackets","shirts","t-shirts","hoodies","sweaters","pants","shorts","skirts","dresses","jumpsuits")

internal data class GuestLook(val id:String,val title:String,val seller:String,val domain:String,val price:String,val options:String,val link:String,val image:String?,val cents:Long,val currency:String,val rating:Double?,val reviews:Int,val tryId:String?,val receivedAt:Long=System.currentTimeMillis()){
    // Expire price separately from the look so paging and saves never reset every five minutes.
    fun withoutExpiredPrice(now:Long)=if(currency.isNotEmpty()&&now-receivedAt>=300_000)copy(price="Check price at retailer",cents=0,currency="")else this
    fun metadataExpired(now:Long)=now-receivedAt>=82_800_000 // 23h, below the provider's 24h limit
}
// Commit only a deliberate horizontal drag across most of the card.
private const val guestSwipeFraction = 0.65f
private data class GuestFilters(val category:String="all",val brand:String="",val shop:String="",val color:String="",val size:String="",val budget:String=""){
    val count get()=listOf(category!="all",brand.isNotBlank(),shop.isNotBlank(),color.isNotBlank(),size.isNotBlank(),budget.isNotBlank()).count{it}
}
private data class GuestPage(val looks:List<GuestLook>, val cursor:String?)
private fun guestSafeHttps(value:String):URL? = runCatching { URL(value).takeIf { it.protocol=="https" && it.userInfo==null && it.port==-1 && it.host.isNotBlank() && value.length<=4096 } }.getOrNull()
private fun guestQuery(params:Map<String,String>)=params.filterValues { it.isNotBlank() }.entries.joinToString("&"){(k,v)->URLEncoder.encode(k,"UTF-8")+"="+URLEncoder.encode(v,"UTF-8")}
private fun guestRequestBytes(url:URL,limit:Int,expectImage:Boolean=false,access:String?=null):ByteArray {
    val conn=url.openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=if(expectImage) 12000 else 25000
        conn.useCaches=false;conn.setRequestProperty("Cache-Control","no-store");if(access!=null)conn.setRequestProperty("Authorization","Bearer "+access)
        when(conn.responseCode){
            200->Unit
            401->error("Catalog unavailable. Try again.")
            403->error("Catalog unavailable. Try again.")
            429->error("Service busy. Try again shortly.")
            503->error("Live catalog is temporarily unavailable.")
            else->error("Unable to complete request.")
        }
        if(expectImage)check(conn.contentType?.substringBefore(';') in listOf("image/jpeg","image/png","image/webp")){"Unexpected image format."}
        check(conn.contentLengthLong<=limit){"Response too large."}
        return conn.inputStream.use{input->val out=ByteArrayOutputStream();val buffer=ByteArray(8192);while(true){val n=input.read(buffer);if(n<0)break;check(out.size()+n<=limit){"Response too large."};out.write(buffer,0,n)};out.toByteArray()}
    }finally{conn.disconnect()}
}
private fun guestBitmap(bytes:ByteArray,maxPixels:Int=1600):ImageBitmap {
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
    check(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192){"Invalid image dimensions."}
    val opts=BitmapFactory.Options().apply{inSampleSize=1;while(maxOf(bounds.outWidth,bounds.outHeight)/inSampleSize>maxPixels)inSampleSize*=2}
    return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)).asImageBitmap()
}
private suspend fun loadGuestPage(params:Map<String,String>,lookupIds:List<String> = emptyList(),access:String?=null):GuestPage=withContext(Dispatchers.IO){
    val endpoint=if(lookupIds.isEmpty())"$guestOrigin/v1/discover?"+guestQuery(params) else "$guestOrigin/v1/catalog/lookup?"+lookupIds.joinToString("&"){"id="+URLEncoder.encode(it,"UTF-8")}
    val root=JSONObject(guestRequestBytes(URL(endpoint),2_000_000,access=access).toString(Charsets.UTF_8))
    check(root.optString("source")=="shopify"){"Unexpected catalog source."}
    val products=root.getJSONArray("products");val looks=mutableListOf<GuestLook>()
    for(i in 0 until minOf(products.length(),20)){
        val p=products.getJSONObject(i);val offers=p.getJSONArray("offers")
        for(j in 0 until minOf(offers.length(),50)){
            val o=offers.getJSONObject(j);val seller=o.getJSONObject("seller");val price=o.getJSONObject("price")
            val link=o.optString("url");if(guestSafeHttps(link)==null)continue
            val amount=price.getLong("amount");val currency=price.getString("currency")
            val label=NumberFormat.getCurrencyInstance().apply{this.currency=Currency.getInstance(currency)}.format(amount/100.0)
            val opts=o.optJSONArray("options");val options=(0 until (opts?.length()?:0)).map{n->opts!!.getJSONObject(n).let{it.getString("name")+": "+it.getString("label")}}.joinToString(" · ")
            val image=o.optString("image_url").takeUnless{it.isBlank()||it=="null"}?:p.optString("image_url").takeUnless{it.isBlank()||it=="null"}
            val tryId=o.optString("try_on_id").takeIf{tryOnEnabled && root.optBoolean("try_on_allowed") && it.matches(Regex("[A-Za-z0-9_-]{1,80}"))}
            val id=p.getString("id")+":"+seller.getString("domain")+(tryId?.let{":approved:"+it}?:"")
            looks+=GuestLook(id,p.getString("title"),seller.getString("name"),seller.getString("domain"),label,options,link,image,amount,currency,o.optJSONObject("rating")?.optDouble("value")?.takeIf{it in 1.0..5.0},o.optJSONObject("rating")?.optInt("count")?.coerceAtLeast(0)?:0,tryId)
        }
    }
    GuestPage(looks.distinctBy{it.id},root.optString("next_cursor").takeUnless{it.isBlank()||it=="null"})
}
private suspend fun guestImageFor(value:String?,width:Int=1080):ImageBitmap?=withContext(Dispatchers.IO){
    val url=value?.let(::guestSafeHttps) ?: return@withContext null
    // Only the known public Shopify CDN, no credentials, redirect, or arbitrary hosts.
    if(url.host!="cdn.shopify.com")return@withContext null
    // Preserve the original product link; request a smaller display-only CDN image.
    val displayUrl=if(url.query?.split("&")?.any{it.substringBefore("=") in listOf("width","height","signature","token")}==true || url.ref!=null)url else URL(url.toExternalForm()+(if(url.query==null)"?" else "&")+"width="+width)
    guestBitmap(guestRequestBytes(displayUrl,8_000_000,expectImage=true),maxPixels=width.coerceIn(540,1600))
}
// Lightweight local relevance model, not a real-time sales or trends feed.
private val styleTerms=listOf("jacket","coat","bomber","shirt","tee","t-shirt","pants","trousers","jeans","dress","hoodie","sweater","shorts","skirt","jumpsuit","linen","denim","leather","cotton","wool","oversized","relaxed","slim","classic","graphic","black","white","blue","green","brown","beige","red")
private val affinityBrands=listOf("zara","h&m","banana republic","old navy","uniqlo","gap","adidas","nike","mango","levi's")
private val guestWordSeparator=Regex("[^a-z0-9-]+")
private fun GuestLook.tasteTags():Set<String>{
    val words=(title+" "+options).lowercase().split(guestWordSeparator).toSet()
    val brandText=(title+" "+seller).lowercase()
    val brandTags=affinityBrands.filter{Regex("(?<![a-z0-9])"+Regex.escape(it)+"(?![a-z0-9])").containsMatchIn(brandText)}.map{"brand:"+it}
    val priceTag=if(currency=="USD"&&cents>0)listOf("budget:"+when{cents<2500->"under25";cents<5000->"25to50";cents<10000->"50to100";cents<20000->"100to200";else->"200plus"})else emptyList()
    return styleTerms.filter{it in words || (it+"s") in words}.toSet()+("seller:"+domain)+brandTags+priceTag
}
private fun persistableTasteTag(tag:String)=tag in styleTerms || affinityBrands.any{tag=="brand:"+it} || tag in listOf("budget:under25","budget:25to50","budget:50to100","budget:100to200","budget:200plus")
private fun outfitRole(look:GuestLook):Int{
    val words=look.title.lowercase().split(guestWordSeparator).toSet()
    fun has(vararg terms:String)=terms.any{it in words || (it+"s") in words}
    return when{
        has("dress","jumpsuit")->4
        has("jacket","coat","bomber","blazer")->3
        has("pants","pant","trousers","trouser","jeans","shorts","skirt")->2
        has("shirt","tee","t-shirt","hoodie","sweater","blouse","top")->1
        else->0
    }
}
private fun outfitCompatibility(a:GuestLook,b:GuestLook):Int{
    val colors=setOf("black","white","gray","grey","navy","beige","cream","brown","red","pink","green","blue","yellow","purple","orange")
    val neutrals=setOf("black","white","gray","grey","navy","beige","cream","brown")
    val x=a.title.lowercase().split(guestWordSeparator).toSet().intersect(colors)
    val y=b.title.lowercase().split(guestWordSeparator).toSet().intersect(colors)
    return when{ x.isEmpty()||y.isEmpty()->0; x.any{it in neutrals}||y.any{it in neutrals}->3; x.intersect(y).isNotEmpty()->2; else->-1 }
}
private fun savedOutfit(looks:List<GuestLook>,rotation:Int):List<GuestLook>{
    val sorted=looks.sortedBy{it.id}
    val tops=sorted.filter{outfitRole(it)==1};val bottoms=sorted.filter{outfitRole(it)==2}
    val dresses=sorted.filter{outfitRole(it)==4};val layers=sorted.filter{outfitRole(it)==3}
    val separates=tops.isNotEmpty()&&bottoms.isNotEmpty()
    val base=if(separates && (dresses.isEmpty()||rotation%2==0)){
        val top=tops[(rotation/2)%tops.size]
        val matches=bottoms.sortedByDescending{outfitCompatibility(top,it)}
        val bottom=matches[(rotation/2/tops.size)%matches.size]
        listOf(top,bottom)
    }else if(dresses.isNotEmpty())listOf(dresses[(rotation/2)%dresses.size])else emptyList()
    return if(base.isNotEmpty()&&layers.isNotEmpty())base+layers.sortedByDescending{layer->base.sumOf{outfitCompatibility(it,layer)}}[rotation%layers.size] else base
}
private data class GuestTasteVote(val id:String,val tags:Set<String>,val keep:Boolean)
private fun rankGuestLooks(looks:List<GuestLook>,preferredCategory:String,budgetCents:Int,history:List<GuestTasteVote>):List<GuestLook>{
    val weights=mutableMapOf<String,Double>()
    history.takeLast(200).asReversed().forEachIndexed{age,vote->
        val recency=1.0/(1.0+age/25.0)
        vote.tags.forEach{tag->weights[tag]=(weights[tag]?:0.0)+(if(vote.keep)2.0 else -1.5)*recency}
    }
    val category=preferredCategory.lowercase().trimEnd('s')
    val ranked=looks.map{look->
        val tags=look.tasteTags()
        val match=category!="all" && tags.any{it==category || (category=="pant"&&it in listOf("pants","trousers","jeans"))}
        val taste=tags.sumOf{(weights[it]?:0.0).coerceIn(-4.0,6.0)}*0.18
        val reviews=if(look.rating!=null&&look.reviews>0) (look.rating/5.0)*kotlin.math.ln(1.0+look.reviews.coerceAtMost(1000))/kotlin.math.ln(1001.0) else 0.0
        look to (taste+reviews+(if(match)0.8 else 0.0)+(if(look.currency=="USD"&&look.cents<=budgetCents)0.35 else 0.0))
    }.sortedByDescending{it.second}.map{it.first}
    if(history.size<5 || ranked.size<5)return ranked
    val remaining=ranked.toMutableList();val result=mutableListOf<GuestLook>()
    while(remaining.isNotEmpty()){
        val pick=if(result.size%5==4)remaining.indexOfFirst{candidate->candidate.tasteTags().none{(weights[it]?:0.0)>0}}.takeIf{it>=0}?:0 else 0
        result.add(remaining.removeAt(pick))
    }
    return result
}
@Composable internal fun GuestDiscover(onSamples:()->Unit,initialQuery:String="",initialBudget:String="",preferredAudience:String="All",preferredCategory:String="All",preferredBudgetCents:Int=15000,saved:androidx.compose.runtime.snapshots.SnapshotStateMap<String,GuestLook> = remember{mutableStateMapOf()},collectionOnly:Boolean=false,accountAccess:String?=null,favoriteSync:GuestFavoriteSync,favoriteSyncScope:kotlinx.coroutines.CoroutineScope=rememberCoroutineScope(),onExplore:()->Unit={},samplePhoto:ImageBitmap?=null,onSamplePhoto:(ImageBitmap?)->Unit={}){
    val scope=rememberCoroutineScope();val uri=LocalUriHandler.current;val haptic=LocalHapticFeedback.current
    var q by remember{mutableStateOf(initialQuery)};var category by remember{mutableStateOf("all")}
    var brand by remember{mutableStateOf("")};var brandInput by remember{mutableStateOf("")}
    var draft by remember{mutableStateOf(GuestFilters())}
    val brands=remember{mutableStateListOf("Adidas","Abercrombie & Fitch","American Eagle","ASOS","Banana Republic","Calvin Klein","Carhartt","COS","Diesel","Everlane","Fossil","Gap","Guess","H&M","Hugo Boss","J.Crew","Levi’s","Lululemon","Mango","Michael Kors","Nike","Old Navy","Patagonia","Polo Ralph Lauren","Puma","Reebok","Tommy Hilfiger","Uniqlo","Urban Outfitters","Versace","Zara")}
    var shop by remember{mutableStateOf("")};var color by remember{mutableStateOf("")};var size by remember{mutableStateOf("")};var budget by remember{mutableStateOf(initialBudget)}
    var filters by remember{mutableStateOf(false)};var localSaved by remember{mutableStateOf(false)}
    val latestAccess by rememberUpdatedState(accountAccess)
    fun syncItem(id:String,keep:Boolean){favoriteSync.enqueue(favoriteSyncScope,accountAccess,id,keep)}
    var cloudJob by remember{mutableStateOf<Job?>(null)}
    LaunchedEffect(accountAccess){cloudJob?.cancel()}
    var cloudStatus by remember(accountAccess){mutableStateOf("")}
    var cloudBusy by remember(accountAccess){mutableStateOf(false)}
    val showSaved=collectionOnly||localSaved

    var gridMode by remember{mutableStateOf(false)};val gridState=rememberLazyGridState()
    val imageSlots=remember{Semaphore(4)}
    var page by remember{mutableStateOf<GuestPage?>(null)};var applied by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var index by remember{mutableIntStateOf(0)};var busy by remember{mutableStateOf(false)};var status by remember{mutableStateOf("")}
    var job by remember{mutableStateOf<Job?>(null)};var generation by remember{mutableIntStateOf(0)}
    var paging by remember{mutableStateOf(false)};var attemptedCursor by remember{mutableStateOf<String?>(null)}
    val retailers=remember{mutableStateMapOf<String,String>()}
    val context=LocalContext.current
    val tastePrefs=remember(context){context.getSharedPreferences("discover_style_v1",0)}
    val tasteHistory=remember{mutableStateListOf<GuestTasteVote>().apply{
        tastePrefs.getString("votes","").orEmpty().lineSequence().take(200).forEach{line->
            val parts=line.split("|",limit=2)
            if(parts.size==2 && parts[0] in listOf("1","0")){
                val tags=parts[1].split(",").filter{persistableTasteTag(it)}.toSet()
                if(tags.isNotEmpty())add(GuestTasteVote("",tags,parts[0]=="1"))
            }
        }
    }}
    fun persistTaste(){
        val rows=tasteHistory.takeLast(200).mapNotNull{vote->
            val tags=vote.tags.filter{persistableTasteTag(it)}.sorted()
            if(tags.isEmpty())null else (if(vote.keep)"1" else "0")+"|"+tags.joinToString(",")
        }
        tastePrefs.edit().putString("votes",rows.joinToString("\n")).apply()
    }
    var selectedTry by remember{mutableStateOf<GuestLook?>(null)}
    var detail by remember{mutableStateOf<GuestLook?>(null)}
    val photos=remember{mutableStateMapOf<String,ImageBitmap>()};val unavailable=remember{mutableStateMapOf<String,Boolean>()}
    fun load(next:Boolean=false){
        if(busy || paging)return
        val dollars=budget.trim().toIntOrNull()
        if(!next&&budget.isNotBlank()&&(dollars==null||dollars !in 1..99999)){status="Enter a valid whole-dollar budget.";return}
        val params=if(next)applied+("cursor" to (page?.cursor?:return)) else mapOf("q" to listOf(brand,if(preferredAudience=="All")"" else preferredAudience.lowercase()+" clothing",q.trim()).filter{it.isNotBlank()}.filter{it.isNotBlank()}.joinToString(" ").take(120),"category" to category,"shop" to shop,"color" to color.trim(),"size" to size.trim(),"max_price_cents" to (dollars?.times(100)?.toString()?:""),"limit" to "12")
        if(!next){selectedTry=null}
        else attemptedCursor=page?.cursor
        job?.cancel();val id=++generation;busy=!next;paging=next;status=""
        job=scope.launch{
            try{
                val loaded=loadGuestPage(params)
                ensureActive();if(generation!=id)return@launch
                if(!next){page=null;index=0;photos.clear();unavailable.clear();attemptedCursor=null;scope.launch{gridState.scrollToItem(0)}}
                if(generation!=id)return@launch
                loaded.looks.forEach{if(retailers.size<80||it.domain in retailers)retailers[it.domain]=it.seller}
                val previous=page
                val ranked=rankGuestLooks(loaded.looks,preferredCategory,preferredBudgetCents,tasteHistory)
                val combined=if(next&&previous!=null)(previous.looks+ranked).distinctBy{it.id}else ranked
                // Bound the session deck; keep a small undo window when paging.
                val consumed=if(gridMode)(gridState.firstVisibleItemIndex-24).coerceAtLeast(0) else (index-24).coerceAtLeast(0)
                val drop=(combined.size-240).coerceAtLeast(0).coerceAtMost(consumed)
                page=GuestPage(combined.drop(drop),loaded.cursor.takeUnless{next&&it==previous?.cursor})
                index=(index-drop).coerceAtLeast(0)
                applied=params-"cursor"
                if(next&&combined.size==(previous?.looks?.size?:0)){attemptedCursor=page?.cursor;status="No new products on this page."}
                else if(loaded.looks.isEmpty())status=if(page?.cursor!=null)"No clothing matches on this page." else "No more matching clothing."
                else if(index>=combined.size-drop)status="No new products. Try another category."
            }catch(e:CancellationException){throw e}catch(e:Exception){if(generation==id)status=(e as? IllegalStateException)?.message?:"Couldn't load products. Try again."}
            finally{if(generation==id){busy=false;paging=false}}
        }
    }
    LaunchedEffect(preferredAudience){
        load()
        while(true){
            delay(30_000)
            val now=System.currentTimeMillis()
            page?.let{p->
                val expiredBefore=p.looks.take(index).count{it.metadataExpired(now)}
                val updated=p.looks.filterNot{it.metadataExpired(now)}.map{it.withoutExpiredPrice(now)}
                if(updated!=p.looks){page=GuestPage(updated,p.cursor);index=(index-expiredBefore).coerceIn(0,updated.size)}
            }
            saved.values.toList().forEach{item->
                if(item.metadataExpired(now))saved.remove(item.id)
                else item.withoutExpiredPrice(now).let{if(it!=item)saved[item.id]=it}
            }
            detail?.let{item->if(item.metadataExpired(now))detail=null else detail=item.withoutExpiredPrice(now)}
            selectedTry?.let{item->if(item.metadataExpired(now))selectedTry=null else item.withoutExpiredPrice(now).let{if(it!=item)selectedTry=it}}
            if(page?.looks.isNullOrEmpty()&&saved.isEmpty())retailers.clear()
        }
    }
    val current=page?.looks?.getOrNull(index)
    // Keep the previous photo for undo, plus current and next two. Restart only when URLs change.
    val urls=if(gridMode||showSaved)emptyList() else page?.looks?.drop((index-1).coerceAtLeast(0))?.take(if(index==0)3 else 4)?.mapNotNull{it.image}?.distinct().orEmpty()
    var photoRetry by remember{mutableIntStateOf(0)}
    LaunchedEffect(urls,photoRetry){
        photos.keys.toList().filter{it !in urls}.forEach{photos.remove(it)}
        unavailable.keys.toList().filter{it !in urls}.forEach{unavailable.remove(it)}
        coroutineScope {
            // The visible image and next two load independently, so a slow photo cannot block the others.
            urls.filter{it !in photos && it !in unavailable}.forEach{url->launch{
                try{val photo=guestImageFor(url);ensureActive();if(photo!=null)photos[url]=photo else unavailable[url]=true}
                catch(e:CancellationException){throw e}catch(_:Exception){ensureActive();unavailable[url]=true}
            }}
        }
    }
    LaunchedEffect(gridMode,showSaved,page?.cursor,page?.looks?.size){
        if(!gridMode||showSaved)return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.maxOfOrNull{it.index} ?: -1 }
            .distinctUntilChanged().collect{last->
                val count=page?.looks?.size?:0
                if(last>=0&&count>0&&last>=count-4){
                    val cursor=page?.cursor
                    if(cursor!=null&&cursor!=attemptedCursor){delay(550);if(gridMode&&!showSaved&&page?.cursor==cursor&&cursor!=attemptedCursor)load(true)}
                }
            }
    }
    val swipeAddedSaves=remember{mutableStateMapOf<String,Boolean>()}
    fun undoVote(){
        if(index<=0)return
        index--;val item=page?.looks?.getOrNull(index)?:return
        if(swipeAddedSaves.remove(item.id)==true){saved.remove(item.id);syncItem(item.id,false)};val h=tasteHistory.indexOfLast{it.id==item.id};if(h>=0)tasteHistory.removeAt(h);persistTaste()
    }
    fun vote(keep:Boolean){val item=current?:return;swipeAddedSaves[item.id]=keep && item.id !in saved;if(keep){saved[item.id]=item;syncItem(item.id,true)}
        tasteHistory.add(GuestTasteVote(item.id,item.tasteTags(),keep));if(tasteHistory.size>200)tasteHistory.removeAt(0);persistTaste()
        if(swipeAddedSaves.size>240){swipeAddedSaves.keys.firstOrNull()?.let{swipeAddedSaves.remove(it)}}
        index++;page?.let{p->page=GuestPage(p.looks.take(index+1)+rankGuestLooks(p.looks.drop(index+1),preferredCategory,preferredBudgetCents,tasteHistory),p.cursor)}
        haptic.performHapticFeedback(HapticFeedbackType.LongPress);if((page?.looks?.size?:0)-index<=3 && page?.cursor!=null && page?.cursor!=attemptedCursor)load(true)}
    detail?.let{item->GuestProductDetails(item,item.id in saved,imageSlots,onClose={detail=null},onSave={if(item.id in saved){saved.remove(item.id);syncItem(item.id,false);val h=tasteHistory.indexOfLast{it.id==item.id&&it.keep};if(h>=0)tasteHistory.removeAt(h)}else{saved[item.id]=item;syncItem(item.id,true);tasteHistory.add(GuestTasteVote(item.id,item.tasteTags(),true));if(tasteHistory.size>200)tasteHistory.removeAt(0)};persistTaste()},onShop={runCatching{uri.openUri(item.link)}},onTry={detail=null;selectedTry=item})}
    selectedTry?.let{item->key(item.id){GuestCatalogMirror(item,onClose={selectedTry=null},samplePhoto=samplePhoto,onSamplePhoto=onSamplePhoto)}}
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        if(accountAccess!=null){
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=favoriteSync.enabled,onCheckedChange={favoriteSync.enabled=it});Text("Sync new favorite changes")}
            if(favoriteSync.status.isNotEmpty())Text(favoriteSync.status)
            if(favoriteSync.enabled && favoriteSync.pendingFailures>0)Button(onClick={favoriteSync.retry(favoriteSyncScope,accountAccess)}){Text("Retry failed changes (${favoriteSync.pendingFailures})")}
        }
        if(showSaved && accountAccess!=null){
            TextButton(enabled=!cloudBusy,onClick={
                val access=accountAccess
                cloudJob=scope.launch{
                    cloudBusy=true
                    try{
                        val ids=withContext(Dispatchers.IO){guestCloudIds(access)}
                        ensureActive()
                        if(latestAccess!=access)return@launch
                        val restored=mutableMapOf<String,GuestLook>()
                        val productIds=ids.mapNotNull{Regex("^gid://shopify/(?:p|Product|ProductVariant)/[A-Za-z0-9_-]{1,180}(?=:)").find(it)?.value}.distinct()
                        for(batch in productIds.chunked(20)){
                            delay(600)
                            val result=loadGuestPage(emptyMap(),batch,access)
                            ensureActive()
                            if(latestAccess!=access)return@launch
                            result.looks.filter{it.id in ids}.forEach{restored[it.id]=it}
                        }
                        ensureActive()
                        if(latestAccess!=access)return@launch
                        restored.values.forEach{saved[it.id]=it}
                        val matched=restored.size
                        cloudStatus="$matched of ${ids.size} cloud favorites matched current listings. Other items are not restored yet."
                    }catch(e:CancellationException){throw e}catch(_:Exception){cloudStatus="Cloud collection unavailable. Local looks unchanged."}finally{cloudBusy=false}
                }
            }){Text("Restore cloud collection")}
            if(cloudStatus.isNotEmpty())Text(cloudStatus)
        }
        Row(verticalAlignment=Alignment.CenterVertically){Text(if(showSaved)"Your collection" else if(gridMode)"Discover" else "For you",fontFamily=FontFamily.Serif,fontSize=30.sp,modifier=Modifier.weight(1f));TextButton(onClick={if(collectionOnly)onExplore() else localSaved=!localSaved}){Text(if(showSaved)"Back to looks" else "♥ Collection (${saved.size})")}}
        
        if(showSaved){
            var showOutfits by remember{mutableStateOf(false)}
            Text("${saved.size} pieces you love",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=!showOutfits,onClick={showOutfits=false},label={Text("All favorites")})
                FilterChip(selected=showOutfits,onClick={showOutfits=true},label={Text("Outfits")})
            }
            if(showOutfits){
            var outfitRotation by remember{mutableIntStateOf(0)}
            val outfit=savedOutfit(saved.values.toList(),outfitRotation)
            Text("Outfit builder",style=MaterialTheme.typography.titleLarge)
            Text("Mix saved pieces with color-aware suggestions.",style=MaterialTheme.typography.bodySmall)
            if(outfit.isEmpty())Text("Save a top and bottom, or a dress, to build an outfit.")
            else{
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    outfit.forEach{item->key(item.id){
                        Column(Modifier.weight(1f)){
                            GuestGridCard(item,true,imageSlots,onSave={saved.remove(item.id);syncItem(item.id,false)},onShop={runCatching{uri.openUri(item.link)}},onTry={selectedTry=item},onDetails={detail=item})
                        }
                    }}
                }
                if(outfit.all{it.currency=="USD"&&it.cents>0&&System.currentTimeMillis()-it.receivedAt<300_000}){
                    Text("Outfit total: "+java.text.NumberFormat.getCurrencyInstance(java.util.Locale.US).format(outfit.sumOf{it.cents}/100.0))
                }else Text("Check current prices at retailers",style=MaterialTheme.typography.labelSmall)
                if(outfit.none{it.tryId!=null})Text("Virtual try-on is available for approved garments only. Use sample garments to test.",style=MaterialTheme.typography.labelSmall)
                TextButton(onClick={outfitRotation=if(outfitRotation==Int.MAX_VALUE)0 else outfitRotation+1}){Text("Mix another outfit")}
            }

            }else if(saved.isEmpty()){
                Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    Column(horizontalAlignment=Alignment.CenterHorizontally){Text("♡",fontSize=48.sp,color=MaterialTheme.colorScheme.primary);Text("Find something you love",style=MaterialTheme.typography.titleLarge);Text("Swipe right to save your favorites.");Button(onClick={if(collectionOnly)onExplore() else localSaved=false}){Text("Explore looks")}}
                }
            }else{
                LazyVerticalGrid(columns=GridCells.Fixed(2),modifier=Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                    items(saved.values.toList().asReversed(),key={it.id}){item->GuestGridCard(item,true,imageSlots,onSave={saved.remove(item.id);syncItem(item.id,false);val h=tasteHistory.indexOfLast{it.id==item.id&&it.keep};if(h>=0)tasteHistory.removeAt(h);persistTaste()},onShop={runCatching{uri.openUri(item.link)}},onTry={selectedTry=item},onDetails={detail=item})}
                }
            }

        }else{
            val activeFilters=GuestFilters(category,brand,shop,color,size,budget)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                TextField(q,{q=it.take(120)},placeholder={Text("Find your style",maxLines=1)},singleLine=true,enabled=!busy,modifier=Modifier.weight(1f),shape=RoundedCornerShape(28.dp),keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={load()}),trailingIcon={IconButton(enabled=!busy,onClick={load()}){Text("⌕",fontSize=24.sp,modifier=Modifier.semantics{contentDescription="Search"})}})
                FilledTonalButton(enabled=!busy,onClick={draft=activeFilters;brandInput="";filters=true},contentPadding=PaddingValues(horizontal=12.dp)){Text(if(activeFilters.count==0)"Filters" else "Filters · "+activeFilters.count)}
                TextButton(enabled=!busy,onClick={gridMode=!gridMode;if(!gridMode)index=gridState.firstVisibleItemIndex.coerceAtMost((page?.looks?.lastIndex?:0).coerceAtLeast(0)) else scope.launch{gridState.scrollToItem(index.coerceAtMost((page?.looks?.lastIndex?:0).coerceAtLeast(0)))}}){Text(if(gridMode)"Swipe" else "Grid")}
            }
            if(activeFilters.count>0)Text(listOf(category.takeUnless{it=="all"}?.replaceFirstChar{it.uppercase()},brand.takeIf{it.isNotBlank()},retailers[shop]?:shop.takeIf{it.isNotBlank()},size.takeIf{it.isNotBlank()},color.takeIf{it.isNotBlank()},budget.takeIf{it.isNotBlank()}?.let{"≤ USD $it"}).filterNotNull().joinToString(" · "),style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(filters)ModalBottomSheet(onDismissRequest={filters=false}){
                val validBudget=draft.budget.isBlank()||draft.budget.trim().toIntOrNull()?.let{it in 1..99999}==true
                Column(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){Text("Filters",style=MaterialTheme.typography.headlineSmall,modifier=Modifier.weight(1f));TextButton(onClick={draft=GuestFilters();brandInput=""}){Text("Reset")}}
                    Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Text("Category",style=MaterialTheme.typography.titleMedium)
                        guestCategories.chunked(3).forEach{group->Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){group.forEach{c->FilterChip(selected=draft.category==c,onClick={draft=draft.copy(category=c)},label={Text(c.replaceFirstChar{it.uppercase()})})}}}
                        HorizontalDivider()
                        Text("Brand",style=MaterialTheme.typography.titleMedium)
                        Text("Brand search may include resale and related products.",style=MaterialTheme.typography.bodySmall)
                        var brandMenu by remember{mutableStateOf(false)}
                        Box{
                            OutlinedButton(onClick={brandMenu=true}){Text(draft.brand.ifBlank{"All brands"}+" ▾")}
                            DropdownMenu(expanded=brandMenu,onDismissRequest={brandMenu=false}){
                                (listOf("")+brands.sorted()).filter{it.isEmpty()||it.contains(brandInput,ignoreCase=true)}.forEach{value->DropdownMenuItem(text={Text(value.ifBlank{"All brands"})},onClick={draft=draft.copy(brand=value);brandMenu=false;brandInput=""})}
                            }
                        }
                        OutlinedTextField(brandInput,{brandInput=it.take(60)},label={Text("Search or enter any brand")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        TextButton(enabled=brandInput.isNotBlank(),onClick={
                            val value=brandInput.trim()
                            val existing=brands.firstOrNull{it.equals(value,ignoreCase=true)}
                            
                            if(existing==null)brands.add(value)
                            draft=draft.copy(brand=existing?:value);brandInput=""
                        }){Text("Select brand")}
                        HorizontalDivider()
                        Text("Retailer",style=MaterialTheme.typography.titleMedium)
                        FilterChip(selected=draft.shop.isEmpty(),onClick={draft=draft.copy(shop="")},label={Text("All retailers")})
                        retailers.entries.sortedBy{it.value}.forEach{(domain,name)->FilterChip(selected=draft.shop==domain,onClick={draft=draft.copy(shop=domain)},label={Text(name,maxLines=2)})}
                        OutlinedTextField(draft.size,{draft=draft.copy(size=it.take(200))},label={Text("Size")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        OutlinedTextField(draft.color,{draft=draft.copy(color=it.take(200))},label={Text("Color")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        OutlinedTextField(draft.budget,{draft=draft.copy(budget=it.take(5))},label={Text("Maximum USD")},singleLine=true,isError=!validBudget,modifier=Modifier.fillMaxWidth())
                    }
                    Button(enabled=validBudget&&!busy,onClick={
                        val changed=draft!=activeFilters
                        category=draft.category;brand=draft.brand;shop=draft.shop;color=draft.color;size=draft.size;budget=draft.budget
                        filters=false;if(changed)load()
                    },modifier=Modifier.fillMaxWidth()){Text("Show products")}
                    Spacer(Modifier.height(12.dp))
                }
            }
            if(gridMode){
                val looks=page?.looks.orEmpty()
                LazyVerticalGrid(columns=GridCells.Fixed(2),state=gridState,modifier=Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    items(looks,key={it.id}){item->GuestGridCard(item,item.id in saved,imageSlots,onSave={if(item.id in saved){saved.remove(item.id);syncItem(item.id,false);val h=tasteHistory.indexOfLast{it.id==item.id&&it.keep};if(h>=0)tasteHistory.removeAt(h);persistTaste()} else {saved[item.id]=item;syncItem(item.id,true);tasteHistory.add(GuestTasteVote(item.id,item.tasteTags(),true));if(tasteHistory.size>200)tasteHistory.removeAt(0);persistTaste()}},onShop={runCatching{uri.openUri(item.link)}},onTry={selectedTry=item},onDetails={detail=item})}
                    if(busy || paging) item(span={GridItemSpan(maxLineSpan)}){GuestLoadingBar(if(paging)"Finding more looks…" else "Finding your next looks…")}
                    if(busy&&looks.isEmpty())items(4){GuestLoadingCard(showDetails=true)}
                    if(!busy&&!paging) item(span={GridItemSpan(maxLineSpan)}){
                        Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                            if(status.isNotBlank())Text(status) else if(looks.isEmpty())Text("No matching looks")
                            if(page?.cursor!=null || looks.isEmpty())TextButton(onClick={load(page?.cursor!=null)}){Text(if(page?.cursor!=null)"More looks" else "Try again")}
                            else Text("You’re all caught up",style=MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                Text("Live retailer listings · verify at checkout.",fontSize=11.sp)
                TextButton(onClick=onSamples){Text("Explore sample collection")}
            }else{
            if(busy || paging){GuestLoadingBar(if(paging && current!=null)"Finding more looks…" else "Finding your next looks…")}
            if(current!=null){
                var x by remember(current.id){mutableFloatStateOf(0f)}
                var dragging by remember(current.id){mutableStateOf(false)}
                var exiting by remember(current.id){mutableStateOf(false)}
                val slide by animateFloatAsState(x,if(dragging) androidx.compose.animation.core.snap() else if(exiting) androidx.compose.animation.core.tween(260,easing=androidx.compose.animation.core.FastOutSlowInEasing) else spring(dampingRatio=0.78f,stiffness=420f),label="guestSlide")
                Box(Modifier.weight(1f).fillMaxWidth()){
                    val next=page?.looks?.getOrNull(index+1)
                    if(next!=null){
                        Surface(shape=RoundedCornerShape(28.dp),modifier=Modifier.matchParentSize().graphicsLayer{
                            val progress=(kotlin.math.abs(if(dragging)x else slide)/this.size.width.coerceAtLeast(1f)).coerceIn(0f,1f)
                            scaleX=0.94f+0.06f*progress;scaleY=scaleX;translationY=12.dp.toPx()*(1f-progress)
                        }){
                            Column(Modifier.padding(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){
                                    val bitmap=next.image?.let{photos[it]}
                                    if(bitmap!=null)Image(bitmap,null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                }
                                Text(next.title,fontFamily=FontFamily.Serif,fontSize=22.sp,maxLines=2)
                                Text(next.seller+" · "+next.price,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                Surface(shape=RoundedCornerShape(28.dp),shadowElevation=3.dp,modifier=Modifier.fillMaxSize().pointerInput(current.id,busy){
                            detectHorizontalDragGestures(
                                onDragStart={if(!exiting){x=slide;dragging=true}},
                                onDragCancel={if(!exiting){dragging=false;x=0f}},
                                onDragEnd={
                                    val distance=x;val threshold=this.size.width*guestSwipeFraction
                                    if(!exiting){
                                        if(!busy&&threshold>0&&kotlin.math.abs(distance)>=threshold){
                                            val target=if(distance>0)this.size.width*1.4f else -this.size.width*1.4f
                                            exiting=true;dragging=false;x=target
                                            scope.launch{delay(270);if(page?.looks?.getOrNull(index)?.id==current.id)vote(distance>0)}
                                        }else{dragging=false;x=0f}
                                    }
                                }
                            ){change,delta->if(!exiting){change.consume();x+=delta}}
                        }.graphicsLayer{translationX=if(dragging)x else slide;rotationZ=((if(dragging)x else slide)/this.size.width.coerceAtLeast(1f)*12f).coerceIn(-18f,18f)}){
                    Column(Modifier.padding(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){
                            val photo=current.image?.let{photos[it]}
                            Box(Modifier.fillMaxSize().clickable{detail=current},contentAlignment=Alignment.Center){
                                key(current.id){Crossfade(targetState=photo,label="retailerPhoto"){bitmap->
                                    if(bitmap!=null)Image(bitmap,current.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                    else if(current.image==null || unavailable[current.image]==true)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){Text("Retailer photo unavailable");if(current.image!=null)TextButton(onClick={unavailable.remove(current.image);photoRetry++}){Text("Retry photo")}}}
                                    else GuestLoadingCard(showDetails=false)
                                }}
                            }
                            if((dragging||exiting)&&kotlin.math.abs(x)>24f){
                                val keep=x>0
                                Surface(color=if(keep)Color(0xFFAD235D) else Color(0xFF53445C),shape=RoundedCornerShape(24.dp),modifier=Modifier.align(Alignment.TopCenter).padding(16.dp)){
                                    Text(if(keep)"♥  LIKE" else "✕  PASS",color=Color.White,fontSize=24.sp,modifier=Modifier.padding(horizontal=20.dp,vertical=10.dp))
                                }
                            }
                        }
                        Text(current.title,fontFamily=FontFamily.Serif,fontSize=22.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(current.seller+" · "+current.price,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                        if(current.rating!=null&&current.reviews>0)Text("★ ${current.rating} · ${current.reviews} reviews",style=MaterialTheme.typography.labelMedium)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            if(current.tryId!=null) Button(onClick={selectedTry=current},modifier=Modifier.weight(1f)){Text("Try on me")}
                            OutlinedButton(onClick={runCatching{uri.openUri(current.link)}},modifier=Modifier.weight(1f)){Text("Shop")}
                        }
                    }
                }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=!busy&&!exiting&&index>0,onClick={undoVote()},modifier=Modifier.heightIn(min=48.dp).semantics{contentDescription="Undo last swipe"}){Text("↶ Undo")}
                    OutlinedButton(enabled=!busy&&!exiting,onClick={vote(false)},modifier=Modifier.heightIn(min=48.dp).semantics{contentDescription="Pass this look"}){Text("✕ Pass")}
                    Button(enabled=!busy&&!exiting,onClick={vote(true)},modifier=Modifier.heightIn(min=48.dp).semantics{contentDescription="Like and save this look"}){Text("♥ Like")}
                }
            }else if(busy || paging){GuestLoadingCard(showDetails=true)}else{Text(if(status.isBlank())"No matching looks" else status);Button(onClick={if(page?.cursor!=null)load(true)else load()},modifier=Modifier.fillMaxWidth()){Text(if(page?.cursor!=null)"More looks" else "Try again")};if(index>0)TextButton(onClick={undoVote()}){Text("Undo last choice")}}
            if(status.isNotBlank()&&current!=null)Text(status)
            if(!busy&&!paging&&page?.cursor!=null&&current!=null)TextButton(onClick={load(true)}){Text("More looks")}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("Verify at checkout",fontSize=11.sp,modifier=Modifier.weight(1f));TextButton(onClick=onSamples){Text("Samples",fontSize=12.sp)}}
            }
        }
    }
}

// Indeterminate by design: no fake progress percentages for a retailer request.
@Composable private fun GuestLoadingBar(label:String){
    Column(Modifier.fillMaxWidth().semantics{contentDescription=label},verticalArrangement=Arrangement.spacedBy(6.dp)){
        LinearProgressIndicator(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(8.dp)),
            color=MaterialTheme.colorScheme.primary,trackColor=MaterialTheme.colorScheme.secondaryContainer)
        Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable private fun GuestLoadingCard(showDetails:Boolean){
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Box(Modifier.fillMaxWidth().aspectRatio(4f/5f).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment=Alignment.Center){
            if(!showDetails)CircularProgressIndicator(Modifier.size(28.dp),strokeWidth=2.dp)
        }
        if(showDetails){
            Box(Modifier.fillMaxWidth(.68f).height(22.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
            Box(Modifier.fillMaxWidth(.42f).height(15.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
            Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.secondaryContainer))
        }
    }
}

@Composable private fun GuestGridCard(item:GuestLook,saved:Boolean,slots:Semaphore,onSave:()->Unit,onShop:()->Unit,onTry:()->Unit,onDetails:()->Unit){
    var photo by remember(item.image){mutableStateOf<ImageBitmap?>(null)}
    var complete by remember(item.image){mutableStateOf(false)}
    LaunchedEffect(item.image){
        if(item.image!=null)try{photo=slots.withPermit{guestImageFor(item.image,540)}}
        catch(e:CancellationException){throw e}catch(_:Exception){}
        complete=true
    }
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        Box(Modifier.fillMaxWidth().aspectRatio(4f/5f).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick=onDetails),contentAlignment=Alignment.Center){
            Crossfade(targetState=photo,label="gridPhoto"){bitmap->
                if(bitmap!=null)Image(bitmap,item.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                else if(complete)Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("Photo unavailable",style=MaterialTheme.typography.labelSmall)}
                else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)}
            }
        }
        Text(item.seller,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
        Text(item.title,style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.clickable(onClick=onDetails))
        Row(verticalAlignment=Alignment.CenterVertically){Text(item.price,modifier=Modifier.weight(1f));TextButton(onClick=onSave){Text(if(saved)"Saved" else "Save")}}
        if(item.tryId!=null)OutlinedButton(onClick=onTry,modifier=Modifier.fillMaxWidth()){Text("Try on")}
    }
}


@Composable private fun GuestCatalogMirror(item:GuestLook,onClose:()->Unit,samplePhoto:ImageBitmap?,onSamplePhoto:(ImageBitmap?)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var source by remember{mutableStateOf<Uri?>(null)}
    var person by remember{mutableStateOf(samplePhoto)}
    var result by remember{mutableStateOf<ImageBitmap?>(null)}
    var comparison by remember{mutableStateOf("After")}
    var expanded by remember{mutableStateOf(false)}
    var consent by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var renderJob by remember{mutableStateOf<Job?>(null)}
    var loading by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf<String?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null && uri!=source){person=null;onSamplePhoto(null);result=null;consent=false;message=null;loading=true;source=uri}
    }
    LaunchedEffect(source){
        val uri=source ?: return@LaunchedEffect
        loading=true
        try{
            person=withContext(Dispatchers.IO){
                check(Build.VERSION.SDK_INT>=28)
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)){decoder,info,_->
                    decoder.setTargetSampleSize(((maxOf(info.size.width,info.size.height)-1)/1200+1).coerceAtLeast(1))
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }
            onSamplePhoto(person)
        }catch(e:CancellationException){throw e}catch(_:Exception){message="Could not load sample image."}
        finally{loading=false}
    }
    ModalBottomSheet(onDismissRequest=onClose){
        Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("Your mirror",fontFamily=FontFamily.Serif,fontSize=28.sp)
            Text(item.title+" · "+item.seller,style=MaterialTheme.typography.titleMedium)
            if(item.options.isNotBlank())Text(item.options,style=MaterialTheme.typography.bodySmall)
            Text("Use a licensed or synthetic non-sensitive sample photo. The approved retailer image is resolved securely by SWAY.")
            person?.let{Image(it,"Original sample",Modifier.fillMaxWidth().height(180.dp),contentScale=ContentScale.Fit)}
            OutlinedButton(enabled=!busy&&!loading,onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}){Text(if(person==null)"Choose sample photo" else "Replace sample photo")}
            if(person!=null)TextButton(enabled=!busy&&!loading,onClick={person=null;source=null;result=null;consent=false;onSamplePhoto(null)}){Text("Remove sample photo")}
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=consent,onCheckedChange={consent=it},enabled=!busy)
                Text("I have permission to use this sample and agree to send it to the cloud AI provider for an appearance preview.")
            }
            Button(enabled=person!=null&&consent&&!busy&&!loading&&result==null,onClick={
                if(busy || loading || !consent || result!=null)return@Button
                val original=person?:return@Button
                val id=item.tryId?:return@Button
                busy=true;consent=false;message=null
                renderJob=scope.launch{
                    try{val token=getOrEnrollBetaSession(context);val rendered=generateCatalogTryOn(original,token,id);ensureActive();comparison="After";expanded=false;result=rendered}
                    catch(e:CancellationException){throw e}catch(e:Exception){ensureActive();message=((e as? IllegalStateException)?.message?:"Preview unavailable.")+" Your photo is still here. Confirm consent to retry."}
                    finally{busy=false}
                }
            },modifier=Modifier.fillMaxWidth()){Text("Create preview")}
            if(busy){GuestLoadingBar("Creating your look…");TextButton(onClick={renderJob?.cancel();renderJob=null;person=null;source=null;result=null;consent=false;onSamplePhoto(null);message="Preview canceled. Server processing may continue."}){Text("Cancel and clear photo")}}
            message?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            result?.let{rendered->
                Text("Your new look",fontFamily=FontFamily.Serif,fontSize=28.sp)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    listOf("Before","After","Compare").forEach{mode->FilterChip(selected=comparison==mode,onClick={comparison=mode},label={Text(mode)})}
                }
                if(comparison=="Compare"){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        listOf("Before" to person,"After" to rendered).forEach{(label,bitmap)->
                            Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally){
                                bitmap?.let{Image(it,label,Modifier.fillMaxWidth().aspectRatio(3f/4f).clip(RoundedCornerShape(16.dp)),contentScale=ContentScale.Fit)}
                                Text(label,style=MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }else{
                    val shown=if(comparison=="Before")person else rendered
                    shown?.let{Image(it,comparison,Modifier.fillMaxWidth().height(if(expanded)520.dp else 340.dp).clip(RoundedCornerShape(20.dp)),contentScale=ContentScale.Fit)}
                    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Reduce preview" else "Enlarge preview")}
                }
                TextButton(onClick={result=null;consent=false;comparison="After"}){Text("Try another preview")}
            }
            Text("Appearance only, not measured fit. The provider may retain uploads. Your sample photo stays in this app session until removed. Closing may not cancel server work.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=onClose){Text("Back to looks")}
        }
    }
}


@Composable private fun GuestProductDetails(item:GuestLook,saved:Boolean,slots:Semaphore,onClose:()->Unit,onSave:()->Unit,onShop:()->Unit,onTry:()->Unit){
    var photo by remember(item.image){mutableStateOf<ImageBitmap?>(null)}
    var complete by remember(item.image){mutableStateOf(false)}
    LaunchedEffect(item.image){try{item.image?.let{photo=slots.withPermit{guestImageFor(it,900)}}}catch(e:CancellationException){throw e}catch(_:Exception){};complete=true}
    ModalBottomSheet(onDismissRequest=onClose){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){Text("The details",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f));TextButton(onClick=onClose){Text("Done")}}
            Box(Modifier.fillMaxWidth().aspectRatio(4f/5f).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){photo?.let{Image(it,item.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)}?:if(complete)Text("Photo unavailable")else CircularProgressIndicator()}
            Text(item.seller,style=MaterialTheme.typography.labelLarge)
            Text(item.title,fontFamily=FontFamily.Serif,fontSize=28.sp)
            Text(item.price,style=MaterialTheme.typography.titleLarge)
            if(item.options.isNotBlank())Text(item.options)
            if(item.rating!=null&&item.reviews>0)Text("★ ${item.rating} · ${item.reviews} reviews")
            OutlinedButton(onClick=onSave,modifier=Modifier.fillMaxWidth()){Text(if(saved)"♥ Saved · Remove" else "♡ Save to collection")}
            if(item.tryId!=null)OutlinedButton(onClick=onTry,modifier=Modifier.fillMaxWidth()){Text("Try on me")}
            Button(onClick=onShop,modifier=Modifier.fillMaxWidth()){Text("Shop this look")}
            Text("Check current price and availability at the retailer.",style=MaterialTheme.typography.bodySmall)
        }
    }
}

private fun guestCloudIds(access:String):Set<String>{
    val ids=mutableSetOf<String>();val cursors=mutableSetOf<String>();var cursor:String?=null
    do{
        val url=URL(guestOrigin+"/v1/account/collection"+(cursor?.let{"?"+guestQuery(mapOf("after" to it))}?:""))
        val conn=url.openConnection() as HttpURLConnection
        try{
            conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=15000;conn.useCaches=false
            conn.setRequestProperty("Authorization","Bearer "+access)
            check(conn.responseCode==200)
            val bytes=conn.inputStream.use{input->val out=ByteArrayOutputStream();val buf=ByteArray(8192);while(true){val n=input.read(buf);if(n<0)break;check(out.size()+n<=200000);out.write(buf,0,n)};out.toByteArray()}
            val root=JSONObject(String(bytes,Charsets.UTF_8));val rows=root.getJSONArray("items")
            for(i in 0 until rows.length())ids.add(rows.getJSONObject(i).getString("id"))
            val next=if(root.isNull("next_cursor"))null else root.getString("next_cursor")
            check(next==null||cursors.add(next));cursor=next
        }finally{conn.disconnect()}
    }while(cursor!=null)
    return ids
}

private fun guestWriteItem(access:String,id:String,keep:Boolean):Boolean{
    val url=URL(guestOrigin+"/v1/account/collection/item?"+guestQuery(mapOf("item" to id)))
    val current=JSONObject(guestRequestBytes(url,2048,access=access).toString(Charsets.UTF_8))
    val revision=current.getInt("revision")
    if(current.getBoolean("saved")==keep)return true
    val conn=url.openConnection() as HttpURLConnection
    try{
        conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=15000;conn.useCaches=false
        conn.requestMethod="PUT";conn.doOutput=true
        conn.setRequestProperty("Authorization","Bearer "+access);conn.setRequestProperty("Content-Type","application/json")
        conn.outputStream.use{it.write(JSONObject().put("saved",keep).put("revision",revision).toString().toByteArray(Charsets.UTF_8))}
        return conn.responseCode==200
    }finally{conn.disconnect()}
}

internal class GuestFavoriteSync(private val context:android.content.Context){
    private val journal=mutableMapOf<String,Boolean>()
    private val file=android.util.AtomicFile(java.io.File(context.noBackupFilesDir,"favorite-pending-v1.json"))
    private fun persist():Boolean{
        val subject=guestSyncSubject(access) ?: return false
        return try{
            val data=JSONObject().put("subject",subject).put("items",JSONObject(journal as Map<*,*>)).toString().toByteArray(Charsets.UTF_8)
            val out=file.startWrite()
            try{out.write(data);file.finishWrite(out);true}catch(e:Exception){file.failWrite(out);false}
        }catch(_:Exception){false}
    }
    private fun restore(){
        journal.clear()
        try{
            val root=JSONObject(String(file.readFully(),Charsets.UTF_8))
            if(root.optString("subject")!=guestSyncSubject(access)){file.delete();return}
            val items=root.getJSONObject("items")
            items.keys().forEach{id->if(id.length in 1..256 && items.opt(id) is Boolean)journal[id]=items.getBoolean(id)}
            failed.putAll(journal)
        }catch(_:Exception){file.delete()}
    }
    var enabled by mutableStateOf(false)
    var status by mutableStateOf("")
    private var access:String?=null
    private val lock=kotlinx.coroutines.sync.Mutex()
    private val jobs=mutableListOf<Job>()
    private val failed=mutableStateMapOf<String,Boolean>()
    private val latest=mutableMapOf<String,Long>()
    private var sequence=0L
    private var epoch=0L
    val pendingFailures:Int get()=failed.size
    fun retry(scope:kotlinx.coroutines.CoroutineScope,token:String?){failed.toMap().forEach{(id,keep)->enqueue(scope,token,id,keep)}}
    fun reset(next:String?){
        if(access==next)return
        val same=guestSyncSubject(access)?.let{it==guestSyncSubject(next)}==true
        if(same){access=next;return}
        jobs.forEach{it.cancel()};jobs.clear()
        val previous=access
        epoch++;access=next;enabled=false;status="";failed.clear();latest.clear();journal.clear()
        if(previous!=null || next==null)file.delete()
        if(next!=null)restore()
    }
    fun enqueue(scope:kotlinx.coroutines.CoroutineScope,token:String?,id:String,keep:Boolean){
        if(!enabled||token==null||access!=token)return
        val version=++sequence;val generation=epoch;latest[id]=version
        journal[id]=keep
        if(!persist()){failed[id]=keep;status="Could not save pending change on device.";return}
        failed.remove(id)
        jobs.removeAll{it.isCompleted}
        jobs.add(scope.launch{
            try{
                lock.lock()
                try{
                    ensureActive()
                    if(epoch!=generation||latest[id]!=version)return@launch
                    val current=access ?: return@launch
                    val ok=withContext(Dispatchers.IO){guestWriteItem(current,id,keep)}
                    if(epoch==generation&&latest[id]==version){latest.remove(id);if(ok){journal.remove(id);if(!persist()){journal[id]=keep;failed[id]=keep}else failed.remove(id)} else failed[id]=keep;status=if(ok)"Cloud collection updated." else "Cloud conflict or unavailable. Local change kept."}
                }finally{lock.unlock()}
            }catch(e:CancellationException){throw e}catch(_:Exception){if(epoch==generation&&latest[id]==version){latest.remove(id);failed[id]=keep;status="Cloud sync failed. Local change kept."}}
        })
    }
}

private fun guestSyncSubject(token:String?):String?=try{
    val parts=token?.split('.') ?: emptyList()
    if(parts.size!=3)null else JSONObject(String(android.util.Base64.decode(parts[1],android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING),Charsets.UTF_8)).optString("sub").takeIf{it.matches(Regex("[0-9a-fA-F-]{36}"))}
}catch(_:Exception){null}
