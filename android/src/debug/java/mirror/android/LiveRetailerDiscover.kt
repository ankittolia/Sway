@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package mirror.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import java.util.UUID

private const val origin = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev"
private val categories = listOf("all","jackets","shirts","t-shirts","hoodies","sweaters","pants","shorts","skirts","dresses","jumpsuits")

private data class RetailLook(val id:String,val title:String,val seller:String,val domain:String,val price:String,val options:String,val link:String,val image:String?,val tryId:String?)
private data class RetailPage(val looks:List<RetailLook>, val cursor:String?)
private fun validToken(token:String)=token.length in 32..256 && token.none { it.isWhitespace() }
private fun safeHttps(value:String):URL? = runCatching { URL(value).takeIf { it.protocol=="https" && it.userInfo==null && it.port==-1 && it.host.isNotBlank() && value.length<=4096 } }.getOrNull()
private fun query(params:Map<String,String>)=params.filterValues { it.isNotBlank() }.entries.joinToString("&"){(k,v)->URLEncoder.encode(k,"UTF-8")+"="+URLEncoder.encode(v,"UTF-8")}
private fun requestBytes(url:URL,token:String?,limit:Int,body:ByteArray?=null,boundary:String?=null,expectImage:Boolean=false):ByteArray {
    val conn=url.openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects=false;conn.connectTimeout=10000;conn.readTimeout=if(body==null) 20000 else 195000
        conn.useCaches=false;conn.setRequestProperty("Cache-Control","no-store")
        if(token!=null)conn.setRequestProperty("Authorization","Bearer $token")
        if(body!=null){conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary");conn.setFixedLengthStreamingMode(body.size);conn.outputStream.use{it.write(body)}}
        when(conn.responseCode){
            200->Unit
            401->error("Check your developer access code.")
            403->error("This garment is not approved for try-on.")
            429->error("Service busy. Try again shortly.")
            503->error("Developer service is paused or disabled.")
            else->error("Unable to complete request.")
        }
        if(expectImage)check(conn.contentType?.substringBefore(';') in listOf("image/jpeg","image/png","image/webp")){"Unexpected image format."}
        check(conn.contentLengthLong<=limit){"Response too large."}
        return conn.inputStream.use{input->val out=ByteArrayOutputStream();val buffer=ByteArray(8192);while(true){val n=input.read(buffer);if(n<0)break;check(out.size()+n<=limit){"Response too large."};out.write(buffer,0,n)};out.toByteArray()}
    }finally{conn.disconnect()}
}
private fun bitmap(bytes:ByteArray):ImageBitmap {
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
    check(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192){"Invalid image dimensions."}
    val opts=BitmapFactory.Options().apply{inSampleSize=1;while(maxOf(bounds.outWidth,bounds.outHeight)/inSampleSize>1600)inSampleSize*=2}
    return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)).asImageBitmap()
}
private suspend fun loadPage(token:String,params:Map<String,String>):RetailPage=withContext(Dispatchers.IO){
    val root=JSONObject(requestBytes(URL("$origin/v1/catalog/search?"+query(params)),token,2_000_000).toString(Charsets.UTF_8))
    check(root.optString("source")=="shopify"){"Unexpected catalog source."}
    val products=root.getJSONArray("products");val looks=mutableListOf<RetailLook>()
    for(i in 0 until minOf(products.length(),20)){
        val p=products.getJSONObject(i);val offers=p.getJSONArray("offers")
        for(j in 0 until minOf(offers.length(),50)){
            val o=offers.getJSONObject(j);val seller=o.getJSONObject("seller");val price=o.getJSONObject("price")
            val link=o.optString("url");if(safeHttps(link)==null)continue
            val amount=price.getLong("amount");val currency=price.getString("currency")
            val label=NumberFormat.getCurrencyInstance().apply{this.currency=Currency.getInstance(currency)}.format(amount/100.0)
            val opts=o.optJSONArray("options");val options=(0 until (opts?.length()?:0)).map{n->opts!!.getJSONObject(n).let{it.getString("name")+": "+it.getString("label")}}.joinToString(" · ")
            val image=o.optString("image_url").takeUnless{it.isBlank()||it=="null"}?:p.optString("image_url").takeUnless{it.isBlank()||it=="null"}
            looks+=RetailLook(p.getString("id")+":"+seller.getString("domain")+":"+o.getString("id"),p.getString("title"),seller.getString("name"),seller.getString("domain"),label,options,link,image,o.optString("try_on_id").takeIf{it.matches(Regex("[A-Za-z0-9_-]{1,80}"))})
        }
    }
    RetailPage(looks.distinctBy{it.id},root.optString("next_cursor").takeUnless{it.isBlank()||it=="null"})
}
private suspend fun imageFor(value:String?):ImageBitmap?=withContext(Dispatchers.IO){
    val url=value?.let(::safeHttps) ?: return@withContext null
    // Only the known public Shopify CDN, no credentials, redirect, or arbitrary hosts.
    if(url.host!="cdn.shopify.com")return@withContext null
    bitmap(requestBytes(url,null,8_000_000,expectImage=true))
}
private suspend fun render(token:String,item:String,person:ByteArray):ImageBitmap=withContext(Dispatchers.IO){
    require(validToken(token)&&item.matches(Regex("[A-Za-z0-9_-]{1,80}"))&&person.size<=2_000_000)
    val boundary="sway-"+UUID.randomUUID();val body=ByteArrayOutputStream()
    fun text(s:String){body.write(s.toByteArray(Charsets.UTF_8))}
    fun field(name:String,value:String){text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")}
    field("sample_consent","true");field("catalog_item",item)
    text("--$boundary\r\nContent-Disposition: form-data; name=\"person\"; filename=\"sample.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n");body.write(person);text("\r\n--$boundary--\r\n")
    bitmap(requestBytes(URL("$origin/v1/try-on"),token,8_000_000,body.toByteArray(),boundary,true))
}
private data class Sample(val bytes:ByteArray,val image:ImageBitmap)
@Composable internal fun LiveRetailerDiscover(onClose:()->Unit){
    val scope=rememberCoroutineScope();val context=LocalContext.current;val uriHandler=LocalUriHandler.current;val haptic=LocalHapticFeedback.current
    var token by remember{mutableStateOf("")};var q by remember{mutableStateOf("")};var category by remember{mutableStateOf("all")}
    var retailer by remember{mutableStateOf("")};var color by remember{mutableStateOf("")};var size by remember{mutableStateOf("")};var price by remember{mutableStateOf("")}
    var showFilters by remember{mutableStateOf(false)}
    var page by remember{mutableStateOf<RetailPage?>(null)};var applied by remember{mutableStateOf<Map<String,String>>(emptyMap())};var index by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)};var status by remember{mutableStateOf("")};var job by remember{mutableStateOf<Job?>(null)}
    var selected by remember{mutableStateOf<RetailLook?>(null)};var sample by remember{mutableStateOf<Sample?>(null)};var consent by remember{mutableStateOf(false)}
    var result by remember{mutableStateOf<ImageBitmap?>(null)};val cache=remember{mutableStateMapOf<String,ImageBitmap>()};var showSaved by remember{mutableStateOf(false)}
    val saved=remember{mutableStateListOf<String>()};val loved=remember{mutableStateListOf<String>()}
    var stamp by remember{mutableIntStateOf(0)};var epoch by remember{mutableIntStateOf(0)}
    fun clear(){epoch++;job?.cancel();busy=false;page=null;index=0;selected=null;result=null;cache.clear();saved.clear();loved.clear();showSaved=false;stamp++}
    fun clearPhoto(){sample=null;consent=false;cache.clear();result=null}
    LaunchedEffect(stamp){if(page!=null){delay(300000);clear();status="Listings expired. Search again."}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null&&!busy){clearPhoto();busy=true;val id=epoch;job=scope.launch{
            try{
                val decoded=withContext(Dispatchers.IO){
                    check(Build.VERSION.SDK_INT>=28){"Photo picker requires Android 9 or later."}
                    val b=ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)){decoder,info,_->decoder.setTargetSampleSize(((maxOf(info.size.width,info.size.height)-1)/1200+1).coerceAtLeast(1));decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE}
                    val out=ByteArrayOutputStream();check(b.compress(Bitmap.CompressFormat.JPEG,80,out)&&out.size()<=2_000_000){"Sample photo too large."}
                    Sample(out.toByteArray(),b.asImageBitmap())
                };if(epoch==id){sample=decoded;status=""}
            }catch(e:CancellationException){throw e}catch(e:Exception){if(epoch==id)status="Could not load sample photo."}finally{if(epoch==id)busy=false}
        }}
    }
    fun search(next:Boolean=false){
        if(busy||!validToken(token))return
        val dollars=price.trim().toIntOrNull()
        if(!next&&price.isNotBlank()&&(dollars==null||dollars !in 1..99999)){status="Enter a valid whole-dollar budget.";return}
        val params=if(next)applied+mapOf("cursor" to (page?.cursor?:return))else mapOf("category" to category,"q" to q.trim(),"shop" to retailer.trim(),"color" to color.trim(),"size" to size.trim(),"max_price_cents" to (dollars?.times(100)?.toString()?:""),"limit" to "12")
        clear();busy=true;status="Finding looks…";val id=epoch;job=scope.launch{
            try{val loaded=loadPage(token,params);if(epoch==id){page=loaded;applied=params-filterSet;index=0;stamp++;status=if(loaded.looks.isEmpty())"No matching products." else ""}}
            catch(e:CancellationException){throw e}catch(e:Exception){if(epoch==id)status=(e as? IllegalStateException)?.message?:"Catalog unavailable. Try again."}finally{if(epoch==id)busy=false}
        }
    }
    fun generate(look:RetailLook){
        val id=look.tryId?:return;val person=sample?:return;if(!consent||busy||!validToken(token))return
        cache[id]?.let{result=it;return};busy=true;status="Creating your look…";val marker=epoch;job=scope.launch{
            try{val image=render(token,id,person.bytes);if(epoch==marker){if(cache.size>=3)cache.keys.firstOrNull()?.let{cache.remove(it)};cache[id]=image;result=image;status=""}}
            catch(e:CancellationException){throw e}catch(e:Exception){if(epoch==marker)status=(e as? IllegalStateException)?.message?:"Preview unavailable. Try again."}finally{if(epoch==marker)busy=false}
        }
    }
    val visiblePage=page;val look=visiblePage?.looks?.getOrNull(index)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){Text(if(selected!=null)"Your mirror" else "Shop retailers",fontSize=28.sp,fontFamily=FontFamily.Serif,modifier=Modifier.weight(1f));TextButton(enabled=!busy,onClick={if(selected!=null){selected=null;result=null;status=""}else onClose()}){Text("Back")}}
        if(selected==null){
            Text("Developer preview · live Shopify listings",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(token,{clear();clearPhoto();token=it.take(256);status=""},label={Text("Developer access code")},singleLine=true,enabled=!busy,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            TextField(q,{q=it.take(120)},placeholder={Text("Find your next look")},shape=RoundedCornerShape(28.dp),colors=TextFieldDefaults.colors(focusedContainerColor=MaterialTheme.colorScheme.surface,unfocusedContainerColor=MaterialTheme.colorScheme.surface,focusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent),enabled=!busy,singleLine=true,modifier=Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){categories.forEach{c->FilterChip(selected=category==c,enabled=!busy,onClick={category=c},label={Text(c.replaceFirstChar{it.uppercase()})},shape=RoundedCornerShape(24.dp),border=null,colors=FilterChipDefaults.filterChipColors(containerColor=MaterialTheme.colorScheme.surface,selectedContainerColor=MaterialTheme.colorScheme.secondaryContainer))}}
            FilledTonalButton(enabled=!busy,onClick={showFilters=true}){Text("Filters · retailer, size, color & budget")}
            if(showFilters) ModalBottomSheet(onDismissRequest={showFilters=false}){
              Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Refine your search",style=MaterialTheme.typography.headlineSmall)
                OutlinedTextField(retailer,{retailer=it.take(253)},label={Text("Retailer domain")},enabled=!busy,modifier=Modifier.fillMaxWidth(),singleLine=true)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(size,{size=it.take(40)},label={Text("Size")},enabled=!busy,modifier=Modifier.weight(1f),singleLine=true);OutlinedTextField(color,{color=it.take(40)},label={Text("Color")},enabled=!busy,modifier=Modifier.weight(1f),singleLine=true)}
                OutlinedTextField(price,{price=it.take(5)},label={Text("Maximum USD")},enabled=!busy,modifier=Modifier.fillMaxWidth(),singleLine=true)
                Button(onClick={showFilters=false},modifier=Modifier.fillMaxWidth()){Text("Done")}
                Spacer(Modifier.height(16.dp))
              }
            }
            Button(onClick={search()},enabled=!busy&&validToken(token),modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("Find looks")}
            if(visiblePage!=null&&visiblePage.looks.isNotEmpty()){
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    visiblePage.looks.distinctBy{it.domain}.forEach{item->AssistChip(onClick={retailer=item.domain;search()},enabled=!busy,label={Text(item.seller)})}
                }
                TextButton(onClick={showSaved=!showSaved}){Text("Saved this page · "+saved.size)}
                if(showSaved)visiblePage.looks.filter{it.id in saved}.forEach{item->TextButton(onClick={index=visiblePage.looks.indexOf(item);showSaved=false}){Text((if(item.id in loved)"★ " else "")+item.title+" · "+item.seller)}}
            }
            if(look!=null){
                var drag by remember(look.id){mutableFloatStateOf(0f)};var dragY by remember(look.id){mutableFloatStateOf(0f)}
                val slide by animateFloatAsState(drag,spring(),label="retailSlide");val lift by animateFloatAsState(dragY,spring(),label="retailLift")
                fun vote(save:Boolean,love:Boolean=false){if(busy)return;if(save&&look.id !in saved)saved.add(look.id);if(love&&look.id !in loved)loved.add(look.id);haptic.performHapticFeedback(HapticFeedbackType.LongPress);drag=0f;dragY=0f;index++}
                Surface(shape=RoundedCornerShape(24.dp),modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        RetailImage(look,Modifier.fillMaxWidth().aspectRatio(4f/5f).graphicsLayer{translationX=slide;translationY=lift;rotationZ=slide/40f}.pointerInput(look.id,busy){detectDragGestures(onDragStart={drag=0f;dragY=0f},onDragCancel={drag=0f;dragY=0f},onDragEnd={if(dragY< -100&&kotlin.math.abs(dragY)>kotlin.math.abs(drag))vote(true,true)else if(drag>90)vote(true)else if(drag< -90)vote(false)else{drag=0f;dragY=0f}}){change,delta->change.consume();drag+=delta.x;dragY+=delta.y}})
                        Text(look.title,fontFamily=FontFamily.Serif,fontSize=27.sp);Text(look.seller+" · "+look.price);Text(look.options,fontSize=12.sp)
                        Button(enabled=!busy&&look.tryId!=null,onClick={selected=look;result=look.tryId?.let{cache[it]};status="";if(result==null)generate(look)},modifier=Modifier.fillMaxWidth()){Text("Try on me")}
                        if(look.tryId==null)Text("Not yet approved for AI try-on.",fontSize=12.sp)
                        TextButton(onClick={runCatching{uriHandler.openUri(look.link)}},enabled=!busy){Text("View at retailer")}
                    }
                }
                Row(horizontalArrangement=Arrangement.SpaceEvenly,modifier=Modifier.fillMaxWidth()){
                    TextButton(enabled=!busy&&index>0,onClick={index--;page?.looks?.getOrNull(index)?.let{saved.remove(it.id);loved.remove(it.id)}}){Text("Undo")}
                    OutlinedButton(enabled=!busy,onClick={vote(false)}){Text("Pass")}
                    Button(enabled=!busy,onClick={vote(true)}){Text("Save")};TextButton(enabled=!busy,onClick={vote(true,true)}){Text("Love")}
                }
            }
            if(page?.cursor!=null)OutlinedButton(enabled=!busy,onClick={search(true)},modifier=Modifier.fillMaxWidth()){Text("Next results")}
            if(look==null&&visiblePage!=null&&index>0){Text("You've reviewed this page.");TextButton(enabled=!busy,onClick={index--;page?.looks?.getOrNull(index)?.let{saved.remove(it.id);loved.remove(it.id)}}){Text("Undo")}}
        }else{
            val item=selected!!;Text(item.title+" · "+item.seller);RetailImage(item,Modifier.fillMaxWidth().height(120.dp))
            Text("Use a licensed or synthetic sample only. Do not upload personal photos. Sample and authorized garment are sent to Hugging Face.")
            Button(enabled=!busy,onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}){Text(if(sample==null)"Choose sample photo" else "Replace sample")}
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=consent,enabled=!busy,onCheckedChange={consent=it;if(!it){cache.clear();result=null}});Text("I have permission and consent to cloud processing.")}
            Button(enabled=!busy&&consent&&sample!=null,onClick={generate(item)},modifier=Modifier.fillMaxWidth()){Text("Generate preview")}
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Column(Modifier.weight(1f)){Text("Original");sample?.let{Image(it.image,"Original sample",Modifier.fillMaxWidth().height(245.dp),contentScale=ContentScale.Fit)}}
                Column(Modifier.weight(1f)){Text("AI preview");result?.let{Image(it,"Generated preview",Modifier.fillMaxWidth().height(245.dp),contentScale=ContentScale.Fit)}}
            }
            Text("Appearance only · not a size or fit measurement.",fontSize=12.sp)
            TextButton(enabled=!busy,onClick={clearPhoto()}){Text("Remove photo and results")}
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(status.isNotBlank())Text(status)
        Text("Listings, sample and results are in memory only. Leaving this screen clears the developer session.",fontSize=11.sp)
    }
}
private val filterSet=setOf("cursor")
@Composable private fun RetailImage(look:RetailLook,modifier:Modifier){
    var image by remember(look.image){mutableStateOf<ImageBitmap?>(null)}
    var loading by remember(look.image){mutableStateOf(true)}
    LaunchedEffect(look.image){try{image=imageFor(look.image)}catch(e:CancellationException){throw e}catch(_:Exception){image=null}finally{loading=false}}
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){
        val photo=image;if(photo!=null)Image(photo,look.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else if(loading){Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){Text("Loading photo…",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)}} else Text("Retailer image unavailable")
    }
}
