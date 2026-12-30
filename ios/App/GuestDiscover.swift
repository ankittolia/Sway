import SwiftUI
import UIKit
import ImageIO

private let guestOrigin = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev"
private func guestUTF16Prefix(_ value:String,limit:Int)->String {
    var result="",length=0
    for c in value {let units=String(c).utf16.count;if length+units>limit{break};result.append(c);length+=units}
    return result
}
private let guestCategories = ["all","jackets","shirts","t-shirts","hoodies","sweaters","pants","shorts","skirts","dresses","jumpsuits"]
private struct GuestFailure: LocalizedError {
    let message:String
    var errorDescription:String? { message }
}
struct GuestLook: Identifiable, Equatable {
    let id:String
    let title:String
    let seller:String
    let domain:String
    var price:String
    let options:String
    let link:URL
    let image:URL?
    var cents:Int
    var currency:String
    let rating:Double?
    let reviews:Int
    let tryId:String?
    var receivedAt=Date()
    // Price expiry does not invalidate the product or its saved state.
    func withoutExpiredPrice(at now:Date)->GuestLook{
        guard !currency.isEmpty,now.timeIntervalSince(receivedAt)>=300 else{return self}
        var updated=self;updated.price="Check price at retailer";updated.cents=0;updated.currency="";return updated
    }
    func metadataExpired(at now:Date)->Bool{now.timeIntervalSince(receivedAt)>=82_800}
}
private let guestSwipeFraction:CGFloat=0.65
private struct GuestFilters:Equatable {
    var category="all",brand="",shop="",color="",size="",budget=""
    var count:Int{[category != "all",!brand.isEmpty,!shop.isEmpty,!color.isEmpty,!size.isEmpty,!budget.isEmpty].filter{$0}.count}
}
private struct GuestPage { let looks:[GuestLook]; let cursor:String? }
private func safeGuestURL(_ raw:String?)->URL? {
    guard let raw,raw.count<=4096,let c=URLComponents(string:raw),c.scheme=="https",c.user==nil,c.password==nil,c.port==nil,let host=c.host,!host.isEmpty else{return nil}
    return c.url
}
private final class NoGuestRedirect:NSObject,URLSessionTaskDelegate {
    func urlSession(_ session:URLSession,task:URLSessionTask,willPerformHTTPRedirection response:HTTPURLResponse,newRequest request:URLRequest,completionHandler:@escaping (URLRequest?)->Void){completionHandler(nil)}
}
// Reuse a single ephemeral session for connection pooling, without cookies or disk cache.
private let guestSession:URLSession = {
    let config=URLSessionConfiguration.ephemeral
    config.httpShouldSetCookies=false;config.httpCookieStorage=nil;config.urlCache=nil
    config.requestCachePolicy = .reloadIgnoringLocalCacheData
    config.timeoutIntervalForRequest=25;config.timeoutIntervalForResource=30;config.httpMaximumConnectionsPerHost=4
    return URLSession(configuration:config,delegate:NoGuestRedirect(),delegateQueue:nil)
}()
private func guestBytes(_ request:URLRequest,limit:Int,image:Bool=false) async throws -> Data {
    let (stream,response)=try await guestSession.bytes(for:request)
    guard let http=response as? HTTPURLResponse else{throw GuestFailure(message:"Unexpected response.")}
    switch http.statusCode {
    case 200: break
    case 401: throw GuestFailure(message:"Catalog unavailable. Try again.")
    case 403: throw GuestFailure(message:"Catalog unavailable. Try again.")
    case 429: throw GuestFailure(message:"Service busy. Try again shortly.")
    case 503: throw GuestFailure(message:"Live catalog is temporarily unavailable.")
    default: throw GuestFailure(message:"Unable to complete request.")
    }
    if image, !["image/jpeg","image/png","image/webp"].contains(response.mimeType ?? ""){throw GuestFailure(message:"Unexpected image format.")}
    guard response.expectedContentLength <= Int64(limit) else{throw GuestFailure(message:"Response too large.")}
    var data=Data()
    if response.expectedContentLength>0{data.reserveCapacity(Int(response.expectedContentLength))}
    for try await byte in stream { if data.count>=limit{throw GuestFailure(message:"Response too large.")};data.append(byte) }
    return data
}
private func guestThumbnail(_ bytes:Data,max:Int=1600)->UIImage? {
    guard let source=CGImageSourceCreateWithData(bytes as CFData,nil),
          let cg=CGImageSourceCreateThumbnailAtIndex(source,0,[kCGImageSourceCreateThumbnailFromImageAlways:true,kCGImageSourceCreateThumbnailWithTransform:true,kCGImageSourceThumbnailMaxPixelSize:max] as CFDictionary) else{return nil}
    return UIImage(cgImage:cg)
}
private func guestPage(params:[String:String],lookupIds:[String]=[],access:String?=nil) async throws -> GuestPage{
    var url=URLComponents(string:guestOrigin+(lookupIds.isEmpty ? "/v1/discover":"/v1/catalog/lookup"))!
    url.queryItems=lookupIds.isEmpty ? params.filter{!$0.value.isEmpty}.map{URLQueryItem(name:$0.key,value:$0.value)} : lookupIds.map{URLQueryItem(name:"id",value:$0)}
    guard let endpoint=url.url else{throw GuestFailure(message:"Invalid search.")}
    var request=URLRequest(url:endpoint,timeoutInterval:25)
    if let access{request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")}
    let data=try await guestBytes(request,limit:2_000_000)
    guard let root=try JSONSerialization.jsonObject(with:data) as? [String:Any],root["source"] as? String=="shopify",let products=root["products"] as? [[String:Any]] else{throw GuestFailure(message:"Unexpected catalog source.")}
    var looks:[GuestLook]=[];var seen=Set<String>()
    for p in products.prefix(20){
        guard let pid=p["id"] as? String,let title=p["title"] as? String,let offers=p["offers"] as? [[String:Any]] else{continue}
        for o in offers.prefix(50){
            guard o["id"] is String,let seller=o["seller"] as? [String:Any],let name=seller["name"] as? String,let domain=seller["domain"] as? String,let link=safeGuestURL(o["url"] as? String),let price=o["price"] as? [String:Any],let amount=price["amount"] as? Int,let currency=price["currency"] as? String else{continue}
            #if DEBUG
            let tryId = (root["try_on_allowed"] as? Bool == true ? o["try_on_id"] as? String : nil).flatMap{$0.range(of:"^[A-Za-z0-9_-]{1,80}$",options:.regularExpression) == nil ? nil : $0}
            #else
            let tryId:String? = nil
            #endif
            let id="\(pid):\(domain)"+(tryId.map{":approved:"+$0} ?? "");guard seen.insert(id).inserted else{continue}
            let optionText=(o["options"] as? [[String:Any]] ?? []).compactMap{opt->String? in guard let n=opt["name"] as? String,let v=opt["label"] as? String else{return nil};return n+": "+v}.joined(separator:" · ")
            let image=safeGuestURL(o["image_url"] as? String) ?? safeGuestURL(p["image_url"] as? String)
            let formatter=NumberFormatter();formatter.numberStyle = .currency;formatter.currencyCode=currency
            let label=formatter.string(from:NSNumber(value:Double(amount)/100)) ?? "\(currency) \(Double(amount)/100)"
            looks.append(GuestLook(id:id,title:title,seller:name,domain:domain,price:label,options:optionText,link:link,image:image,cents:amount,currency:currency,rating:(o["rating"] as? [String:Any])?["value"] as? Double,reviews:(o["rating"] as? [String:Any])?["count"] as? Int ?? 0,tryId:tryId))
        }
    }
    return GuestPage(looks:looks,cursor:root["next_cursor"] as? String)
}

private func guestDisplayURL(_ original:URL,width:Int)->URL{
    guard var c=URLComponents(url:original,resolvingAgainstBaseURL:false),c.host=="cdn.shopify.com",c.fragment==nil else{return original}
    let items=c.queryItems ?? []
    guard !items.contains(where:{["width","height","signature","token"].contains($0.name)}) else{return original}
    c.queryItems=items+[URLQueryItem(name:"width",value:String(width))]
    return c.url ?? original
}
private func loadGuestPhoto(_ url:URL,width:Int=1080) async -> UIImage? {
    guard url.host=="cdn.shopify.com",let data=try? await guestBytes(URLRequest(url:guestDisplayURL(url,width:width),timeoutInterval:12),limit:8_000_000,image:true),!Task.isCancelled else{return nil}
    return guestThumbnail(data,max:min(1600,max(540,width)))
}
private let guestStyleTerms=["jacket","coat","bomber","shirt","tee","t-shirt","pants","trousers","jeans","dress","hoodie","sweater","shorts","skirt","jumpsuit","linen","denim","leather","cotton","wool","oversized","relaxed","slim","classic","graphic","black","white","blue","green","brown","beige","red"]
private let affinityBrands=["zara","h&m","banana republic","old navy","uniqlo","gap","adidas","nike","mango","levi's"]
private let guestWordSeparator=CharacterSet(charactersIn:"abcdefghijklmnopqrstuvwxyz0123456789-").inverted
private func guestTasteTags(_ look:GuestLook)->Set<String>{
    let words=Set((look.title+" "+look.options).lowercased().components(separatedBy:guestWordSeparator))
    let brandText=(look.title+" "+look.seller).lowercased()
    let brandTags=affinityBrands.filter{brand in
        let pattern="(?<![a-z0-9])"+NSRegularExpression.escapedPattern(for:brand)+"(?![a-z0-9])"
        return brandText.range(of:pattern,options:.regularExpression) != nil
    }.map{"brand:"+$0}
    var priceTags:[String]=[]
    if look.currency=="USD" && look.cents>0{
        let band:String
        switch look.cents{case ..<2500:band="under25";case ..<5000:band="25to50";case ..<10000:band="50to100";case ..<20000:band="100to200";default:band="200plus"}
        priceTags=["budget:"+band]
    }
    return Set(guestStyleTerms.filter{words.contains($0)||words.contains($0+"s")}).union(["seller:"+look.domain]).union(brandTags).union(priceTags)
}
private func persistableTasteTag(_ tag:String)->Bool{
    guestStyleTerms.contains(tag) || affinityBrands.contains{"brand:"+$0==tag} || ["budget:under25","budget:25to50","budget:50to100","budget:100to200","budget:200plus"].contains(tag)
}
private func outfitRole(_ look:GuestLook)->Int{
    let words=Set(look.title.lowercased().components(separatedBy:guestWordSeparator))
    func has(_ terms:String...)->Bool{terms.contains{words.contains($0)||words.contains($0+"s")}}
    if has("dress","jumpsuit"){return 4}
    if has("jacket","coat","bomber","blazer"){return 3}
    if has("pants","pant","trousers","trouser","jeans","shorts","skirt"){return 2}
    if has("shirt","tee","t-shirt","hoodie","sweater","blouse","top"){return 1}
    return 0
}
private func outfitCompatibility(_ a:GuestLook,_ b:GuestLook)->Int{
    let colors:Set<String>=["black","white","gray","grey","navy","beige","cream","brown","red","pink","green","blue","yellow","purple","orange"]
    let neutrals:Set<String>=["black","white","gray","grey","navy","beige","cream","brown"]
    let x=Set(a.title.lowercased().components(separatedBy:guestWordSeparator)).intersection(colors)
    let y=Set(b.title.lowercased().components(separatedBy:guestWordSeparator)).intersection(colors)
    if x.isEmpty || y.isEmpty{return 0}
    if !x.isDisjoint(with:neutrals) || !y.isDisjoint(with:neutrals){return 3}
    return x.isDisjoint(with:y) ? -1:2
}
private func savedOutfit(_ looks:[GuestLook],rotation:Int)->[GuestLook]{
    let sorted=looks.sorted{$0.id<$1.id}
    let tops=sorted.filter{outfitRole($0)==1}, bottoms=sorted.filter{outfitRole($0)==2}
    let dresses=sorted.filter{outfitRole($0)==4}, layers=sorted.filter{outfitRole($0)==3}
    var base:[GuestLook]=[]
    if !tops.isEmpty && !bottoms.isEmpty && (dresses.isEmpty || rotation%2==0){
        let top=tops[(rotation/2)%tops.count]
        let matches=bottoms.sorted{let a=outfitCompatibility(top,$0),b=outfitCompatibility(top,$1);return a==b ? $0.id<$1.id:a>b}
        base=[top,matches[(rotation/2/tops.count)%matches.count]]
    }else if !dresses.isEmpty{base=[dresses[(rotation/2)%dresses.count]]}
    if !base.isEmpty && !layers.isEmpty{let matches=layers.sorted{left,right in
        let a=base.reduce(0){$0+outfitCompatibility($1,left)}
        let b=base.reduce(0){$0+outfitCompatibility($1,right)}
        return a==b ? left.id<right.id:a>b
    };base.append(matches[rotation%matches.count])}
    return base
}
private struct GuestTasteVote { let id:String;let tags:Set<String>;let keep:Bool }
private func rankGuestLooks(_ looks:[GuestLook],category:String,budget:Int,history:[GuestTasteVote])->[GuestLook]{
    var weights:[String:Double]=[:]
    for (age,vote) in history.suffix(200).reversed().enumerated(){
        let recency=1.0/(1.0+Double(age)/25.0)
        for tag in vote.tags{weights[tag,default:0]+=(vote.keep ? 2.0 : -1.5)*recency}
    }
    let preference=category.lowercased().replacingOccurrences(of:"s$",with:"",options:.regularExpression)
    func score(_ look:GuestLook)->Double{
        let tags=guestTasteTags(look)
        let match=preference != "all" && tags.contains{ $0==preference || (preference=="pant" && ["pants","trousers","jeans"].contains($0)) }
        let taste=Double(tags.reduce(0){$0+min(6,max(-4,weights[$1,default:0]))})*0.18
        let review=look.rating.map{value in value>=1 && value<=5 && look.reviews>0 ? (value/5.0)*log(1.0+Double(min(look.reviews,1000)))/log(1001.0):0.0} ?? 0
        return taste+review+(match ? 0.8:0)+(look.currency=="USD" && look.cents<=budget ? 0.35:0)
    }
    var scored: [(index: Int, look: GuestLook, score: Double)] = []
    for (index, look) in looks.enumerated() {
        scored.append((index, look, score(look)))
    }
    scored.sort { lhs, rhs in
        if lhs.score == rhs.score { return lhs.index < rhs.index }
        return lhs.score > rhs.score
    }
    var remaining: [GuestLook] = scored.map { $0.look }
    guard history.count>=5,remaining.count>=5 else{return remaining}
    var result:[GuestLook]=[]
    while !remaining.isEmpty{
        let pick=result.count%5==4 ? (remaining.firstIndex{candidate in !guestTasteTags(candidate).contains{weights[$0,default:0]>0}} ?? 0):0
        result.append(remaining.remove(at:pick))
    }
    return result
}
private struct PhotoLoadKey:Equatable { let urls:[URL];let retry:Int }
struct GuestDiscover:View {
    let onSamples:()->Void
    var preferredAudience:String="All"
    var preferredCategory:String="All"
    var preferredBudgetCents:Int=15000
    init(onSamples:@escaping ()->Void,initialQuery:String="",initialBudget:String="",preferredAudience:String="All",preferredCategory:String="All",preferredBudgetCents:Int=15000,saved:Binding<[String:GuestLook]> = .constant([:]),collectionOnly:Bool=false,accountAccess:String?=nil,favoriteSync:GuestFavoriteSync,onExplore:@escaping ()->Void={},samplePhoto:Binding<Data?> = .constant(nil)){self.onSamples=onSamples;self._query=State(initialValue:initialQuery);self._budget=State(initialValue:initialBudget);self.preferredAudience=preferredAudience;self.preferredCategory=preferredCategory;self.preferredBudgetCents=preferredBudgetCents;self._saved=saved;self.collectionOnly=collectionOnly;self.accountAccess=accountAccess;self.favoriteSync=favoriteSync;self.onExplore=onExplore;self._samplePhoto=samplePhoto}
    @State private var query=""
    @State private var photoRetry=0
    @State private var swipeAddedSaves:[String:Bool]=[:]
    @State private var category="all"
    @State private var brand=""
    @State private var brandInput=""
    @State private var brands=["Adidas","Abercrombie & Fitch","American Eagle","ASOS","Banana Republic","Calvin Klein","Carhartt","COS","Diesel","Everlane","Fossil","Gap","Guess","H&M","Hugo Boss","J.Crew","Levi’s","Lululemon","Mango","Michael Kors","Nike","Old Navy","Patagonia","Polo Ralph Lauren","Puma","Reebok","Tommy Hilfiger","Uniqlo","Urban Outfitters","Versace","Zara"]
    @State private var shop=""
    @State private var size=""
    @State private var color=""
    @State private var budget=""
    @State private var filters=false
    @State private var draft=GuestFilters()
    @State private var gridMode=false
    @State private var tasteHistory:[GuestTasteVote]=[]
    private func restoreTaste(){
        tasteHistory=(UserDefaults.standard.stringArray(forKey:"discover_style_v1") ?? []).prefix(200).compactMap{row in
            let parts=row.split(separator:"|",maxSplits:1)
            guard parts.count==2,parts[0]=="1" || parts[0]=="0" else{return nil}
            let tags=Set(parts[1].split(separator:",").map(String.init).filter{persistableTasteTag($0)})
            guard !tags.isEmpty else{return nil}
            return GuestTasteVote(id:"",tags:tags,keep:parts[0]=="1")
        }
    }
    private func persistTaste(){
        let rows:[String]=tasteHistory.suffix(200).compactMap{vote in
            let tags=vote.tags.filter{persistableTasteTag($0)}.sorted()
            return tags.isEmpty ? nil : (vote.keep ? "1":"0")+"|"+tags.joined(separator:",")
        }
        UserDefaults.standard.set(rows,forKey:"discover_style_v1")
    }
    @State private var gridAnchor:String?
    @State private var page:GuestPage?
    @State private var index=0
    @State private var applied:[String:String]=[:]
    @State private var busy=false
    @State private var paging=false
    @State private var attemptedCursor:String?
    @State private var status=""
    @State private var retailers:[String:String]=[:]
    @Binding var saved:[String:GuestLook]
    @Binding var samplePhoto:Data?
    let collectionOnly:Bool
    let accountAccess:String?
    @ObservedObject var favoriteSync:GuestFavoriteSync
    private func syncItem(_ id:String,_ keep:Bool){favoriteSync.enqueue(accountAccess,id,keep)}
    @State private var cloudJob:Task<Void,Never>?
    @State private var cloudGeneration=UUID()
    @State private var cloudStatus=""
    @State private var cloudBusy=false
    let onExplore:()->Void
    @State private var localSaved=false
    private var showSaved:Bool{collectionOnly || localSaved}
    @State private var showOutfits=false
    @State private var outfitRotation=0
    @State private var selectedTry:GuestLook?
    @State private var detail:GuestLook?
    @State private var photos:[URL:UIImage]=[:]
    @State private var unavailable=Set<URL>()
    @State private var work:Task<Void,Never>?
    @State private var generation=UUID()
    @State private var offset=CGSize.zero
    @State private var exiting=false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var look:GuestLook? {guard let page,page.looks.indices.contains(index) else{return nil};return page.looks[index]}
    private var photoURLs:[URL] {guard !gridMode,!showSaved,let page else{return []};return Array(page.looks.dropFirst(max(0,index-1)).prefix(index==0 ? 3:4).compactMap(\.image))}
    private func search(next:Bool=false){
        guard !busy, !paging else{return}
        var params:[String:String]
        if next{guard let cursor=page?.cursor else{return};params=applied;params["cursor"]=cursor;attemptedCursor=cursor}
        else{
            let dollars=Int(budget)
            if !budget.isEmpty && !(dollars.map{(1...99999).contains($0)} ?? false){status="Enter a valid whole-dollar budget.";return}
            let searchText=[brand,preferredAudience=="All" ? "" : preferredAudience.lowercased()+" clothing",guestUTF16Prefix(query.trimmingCharacters(in:.whitespacesAndNewlines),limit:max(0,120-brand.utf16.count-(brand.isEmpty ? 0 : 1)))].filter{!$0.isEmpty}.joined(separator:" ")
            params=["q":guestUTF16Prefix(searchText,limit:120),"category":category,"shop":shop,"size":String(size.prefix(200)),"color":String(color.prefix(200)),"max_price_cents":dollars.map{String($0*100)} ?? "","limit":"12"]
            
        }
        work?.cancel();generation=UUID();let id=generation;busy = !next;paging=next;status=""
        work=Task{@MainActor in
            defer{if generation==id{busy=false;paging=false}}
            do{
                let value=try await guestPage(params:params)
                guard !Task.isCancelled,generation==id else{return}
                if !next{page=nil;index=0;photos=[:];unavailable=[];attemptedCursor=nil;gridAnchor=nil}
                for item in value.looks where retailers.count<80 || retailers[item.domain] != nil {retailers[item.domain]=item.seller}
                let previous=page
                var seen=Set<String>()
                let ranked=rankGuestLooks(value.looks,category:preferredCategory,budget:preferredBudgetCents,history:tasteHistory)
                let combined=((next ? previous?.looks ?? [] : [])+ranked).filter{seen.insert($0.id).inserted}
                let anchorIndex=gridAnchor.flatMap{anchor in combined.firstIndex(where:{$0.id==anchor})} ?? 0
                let consumed=max(0,(gridMode ? anchorIndex : index)-24)
                let drop=min(max(0,combined.count-240),consumed)
                page=GuestPage(looks:Array(combined.dropFirst(drop)),cursor:next && value.cursor==previous?.cursor ? nil:value.cursor)
                index=max(0,index-drop);params.removeValue(forKey:"cursor");applied=params
                if next && combined.count==(previous?.looks.count ?? 0){attemptedCursor=page?.cursor;status="No new products on this page."}
                else if value.looks.isEmpty{status=page?.cursor != nil ? "No clothing matches on this page." : "No more matching clothing."}
                else if index>=combined.count-drop{status="No new products. Try another category."}
            }catch{if !Task.isCancelled,generation==id{status=(error as? GuestFailure)?.message ?? "Couldn't load products. Try again."}}
        }
    }
    private func vote(_ keep:Bool){
        guard !busy,let look else{return}
        swipeAddedSaves[look.id]=keep && saved[look.id]==nil
        if keep{saved[look.id]=look;syncItem(look.id,true)}
        if swipeAddedSaves.count>240,let key=swipeAddedSaves.keys.first{swipeAddedSaves.removeValue(forKey:key)}
        tasteHistory.append(GuestTasteVote(id:look.id,tags:guestTasteTags(look),keep:keep));if tasteHistory.count>200{tasteHistory.removeFirst()};persistTaste()
        offset = .zero;index+=1
        if let page{self.page=GuestPage(looks:Array(page.looks.prefix(index+1))+rankGuestLooks(Array(page.looks.dropFirst(index+1)),category:preferredCategory,budget:preferredBudgetCents,history:tasteHistory),cursor:page.cursor)}
        UIImpactFeedbackGenerator(style:.soft).impactOccurred()
        if (page?.looks.count ?? 0)-index <= 3,let cursor=page?.cursor,cursor != attemptedCursor{search(next:true)}
    }
    private func undoVote(){if index>0{index-=1;if let look{if swipeAddedSaves.removeValue(forKey:look.id)==true{saved.removeValue(forKey:look.id);syncItem(look.id,false)};if let h=tasteHistory.lastIndex(where:{$0.id==look.id}){tasteHistory.remove(at:h)};persistTaste()}}}
    private var activeFilters:GuestFilters{GuestFilters(category:category,brand:brand,shop:shop,color:color,size:size,budget:budget)}
    private var filterSummary:String{
        [category=="all" ? "" : category.capitalized,brand,retailers[shop] ?? shop,size,color,budget.isEmpty ? "" : "≤ USD "+budget].filter{!$0.isEmpty}.joined(separator:" · ")
    }
    @ViewBuilder private var cloudControls: some View {
                if accountAccess != nil{
                    Toggle("Sync new favorite changes",isOn:$favoriteSync.enabled).onAppear{favoriteSync.reset(accountAccess)}
                    if !favoriteSync.status.isEmpty{Text(favoriteSync.status).font(.caption)}
                    if favoriteSync.enabled && !favoriteSync.failed.isEmpty{Button("Retry failed changes (\(favoriteSync.failed.count))"){favoriteSync.retry(accountAccess)}}
                }
                if showSaved,let access=accountAccess{
                    Button("Restore cloud collection"){
                        cloudBusy=true
                        let restoreGeneration=cloudGeneration
                        cloudJob=Task{@MainActor in
                            defer{if cloudGeneration==restoreGeneration{cloudBusy=false}}
                            do{
                                let ids=try await guestCloudIds(access)
                                guard !Task.isCancelled,cloudGeneration==restoreGeneration else{return}
                                let productIds=Array(Set(ids.compactMap{ id -> String? in
                                    guard let range=id.range(of:"^gid://shopify/(?:p|Product|ProductVariant)/[A-Za-z0-9_-]{1,180}(?=:)",options:.regularExpression) else{return nil}
                                    return String(id[range])
                                })).sorted()
                                var restored:[String:GuestLook]=[:]
                                for start in stride(from:0,to:productIds.count,by:20){
                                    try await Task.sleep(nanoseconds:600_000_000)
                                    let batch=Array(productIds[start..<min(start+20,productIds.count)])
                                    let result=try await guestPage(params:[:],lookupIds:batch,access:access)
                                    guard !Task.isCancelled,cloudGeneration==restoreGeneration else{return}
                                    for item in result.looks where ids.contains(item.id){restored[item.id]=item}
                                }
                                guard !Task.isCancelled,cloudGeneration==restoreGeneration else{return}
                                for item in restored.values{saved[item.id]=item}
                                cloudStatus="\(restored.count) of \(ids.count) cloud favorites matched current listings. Other items are not restored yet."
                            }catch{if !Task.isCancelled && cloudGeneration==restoreGeneration{cloudStatus="Cloud collection unavailable. Local looks unchanged."}}
                        }
                    }.disabled(cloudBusy)
                    if !cloudStatus.isEmpty{Text(cloudStatus).font(.caption)}
                }
    }
    @ViewBuilder private var collectionContent: some View {
                    Text("\(saved.count) pieces you love").font(.subheadline).foregroundStyle(.secondary)
                    Picker("Collection",selection:$showOutfits){Text("All favorites").tag(false);Text("Outfits").tag(true)}.pickerStyle(.segmented)
                    if showOutfits{
                    let outfit=savedOutfit(Array(saved.values),rotation:outfitRotation)
                    Text("Outfit builder").font(.title2)
                    Text("Mix saved pieces with color-aware suggestions.").font(.caption).foregroundStyle(.secondary)
                    if outfit.isEmpty{Text("Save a top and bottom, or a dress, to build an outfit.")}
                    else{
                        HStack(alignment:.top,spacing:8){
                            ForEach(outfit){item in
                                GuestGridCard(item:item,saved:true,onSave:{saved.removeValue(forKey:item.id);syncItem(item.id,false)},onTry:{selectedTry=item},onDetails:{detail=item})
                                    .frame(maxWidth:.infinity)
                            }
                        }
                        if outfit.allSatisfy({$0.currency=="USD" && $0.cents>0 && Date().timeIntervalSince($0.receivedAt)<300}){
                            Text("Outfit total: "+(Double(outfit.reduce(0){$0+$1.cents})/100).formatted(.currency(code:"USD")))
                        }else{Text("Check current prices at retailers").font(.caption)}
                        if outfit.allSatisfy({$0.tryId==nil}){Text("Virtual try-on is available for approved garments only. Use sample garments to test.").font(.caption)}
                        Button("Mix another outfit"){outfitRotation=outfitRotation==Int.max ? 0:outfitRotation+1}
                    }

                    }else if saved.isEmpty{
                        VStack(spacing:12){Image(systemName:"heart").font(.system(size:48)).foregroundStyle(.pink);Text("Find something you love").font(.title2.bold());Text("Swipe right to save your favorites.").foregroundStyle(.secondary);Button("Explore looks"){if collectionOnly{onExplore()}else{localSaved=false}}.buttonStyle(.borderedProminent)}.frame(maxWidth:.infinity).padding(.vertical,48)
                    }else{
                        LazyVGrid(columns:[GridItem(.flexible(),spacing:10),GridItem(.flexible(),spacing:10)],spacing:14){
                            ForEach(saved.values.sorted{$0.title<$1.title}){item in
                                GuestGridCard(item:item,saved:true,onSave:{saved.removeValue(forKey:item.id);syncItem(item.id,false);if let h=tasteHistory.lastIndex(where:{$0.id==item.id && $0.keep}){tasteHistory.remove(at:h)};persistTaste()},onTry:{selectedTry=item},onDetails:{detail=item})
                            }
                        }
                    }
    }
    @ViewBuilder private var gridContent: some View {
                        let looks=page?.looks ?? []
                        let nearTail=Set(looks.suffix(4).map(\.id))
                        LazyVGrid(columns:[GridItem(.flexible(),spacing:10),GridItem(.flexible(),spacing:10)],alignment:.leading,spacing:14){
                            ForEach(looks){item in
                                GuestGridCard(item:item,saved:saved[item.id] != nil,onSave:{
                                    if saved[item.id] != nil{saved.removeValue(forKey:item.id);syncItem(item.id,false);if let h=tasteHistory.lastIndex(where:{$0.id==item.id && $0.keep}){tasteHistory.remove(at:h)}}
                                    else{saved[item.id]=item;syncItem(item.id,true);tasteHistory.append(GuestTasteVote(id:item.id,tags:guestTasteTags(item),keep:true));if tasteHistory.count>200{tasteHistory.removeFirst()}};persistTaste()
                                },onTry:{selectedTry=item},onDetails:{detail=item}).task(id:nearTail.contains(item.id) ? page?.cursor : nil){
                                    guard nearTail.contains(item.id),let cursor=page?.cursor,cursor != attemptedCursor else{return}
                                    do{try await Task.sleep(for:.milliseconds(550))}catch{return}
                                    if gridMode && !showSaved && page?.cursor==cursor && cursor != attemptedCursor{search(next:true)}
                                }
                            }
                            if busy && looks.isEmpty{ForEach(0..<4,id:\.self){_ in GuestGridSkeleton()}}
                        }.scrollTargetLayout()
                        if busy || paging{GuestLoadingBar(label:paging ? "Finding more looks…":"Finding your next looks…")}
                        if !busy && !paging{
                            if !status.isEmpty{Text(status).font(.subheadline)}else if looks.isEmpty{Text("No matching looks")}
                            if page?.cursor != nil || looks.isEmpty{Button(page?.cursor != nil ? "More looks":"Try again"){search(next:page?.cursor != nil)}.buttonStyle(.bordered)}
                            else{Text("You’re all caught up").font(.caption).foregroundStyle(.secondary)}
                        }
    }
    @ViewBuilder private func swipeContent(viewport: GeometryProxy) -> some View {
                    if busy || paging{GuestLoadingBar(label:paging && look != nil ? "Finding more looks…":"Finding your next looks…")}
                    if let look{
                        ZStack{
                            if let next=page?.looks.dropFirst(index+1).first{
                                let progress=reduceMotion ? 0 : min(1,abs(offset.width)/max(1,viewport.size.width))
                                VStack(alignment:.leading,spacing:10){
                                    ZStack{
                                        Color.secondary.opacity(0.1)
                                        if let url=next.image,let photo=photos[url]{Image(uiImage:photo).resizable().scaledToFit()}
                                    }.frame(height:max(150,min(viewport.size.width*1.25,viewport.size.height-220))).clipShape(RoundedRectangle(cornerRadius:20))
                                    Text(next.title).font(.system(size:22,design:.serif)).lineLimit(2)
                                    Text(next.seller+" · "+next.price).font(.subheadline).lineLimit(1)
                                    Color.clear.frame(height:36)
                                }.padding(6).background(.background,in:RoundedRectangle(cornerRadius:28))
                                    .scaleEffect(0.94+0.06*progress).offset(y:12*(1-progress))
                                    .allowsHitTesting(false).accessibilityHidden(true)
                            }
                        VStack(alignment:.leading,spacing:10){
                            GeometryReader{card in
                                ZStack(alignment:.top){
                                    Color.secondary.opacity(0.1)
                                    ZStack{
                                        if let url=look.image,let photo=photos[url]{Image(uiImage:photo).resizable().scaledToFit().transition(.opacity)}
                                        else if let url=look.image,!unavailable.contains(url){ProgressView().tint(.accentColor).accessibilityLabel("Loading retailer photo")}
                                        else{VStack{Text("Retailer photo unavailable");if let url=look.image{Button("Retry photo"){unavailable.remove(url);photoRetry+=1}}}.font(.caption).foregroundStyle(.secondary)}
                                    }.frame(maxWidth:.infinity,maxHeight:.infinity)
                                        
                                    if offset.width != 0 {
                                        let keep=offset.width>0
                                        Label(keep ? "LIKE":"PASS",systemImage:keep ? "heart.fill":"xmark")
                                            .font(.title2.bold()).foregroundStyle(.white).padding(.horizontal,20).padding(.vertical,12)
                                            .background(keep ? Color(red:0.09,green:0.40,blue:0.28) : Color(red:0.62,green:0.19,blue:0.29),in:RoundedRectangle(cornerRadius:20))
                                            .padding(16).opacity(min(1.0, abs(Double(offset.width)) / 80.0)).accessibilityHidden(true)
                                    }
                                }.clipShape(RoundedRectangle(cornerRadius:20))
                                    .contentShape(Rectangle())
                                    .animation(reduceMotion ? nil:.easeInOut(duration:0.2),value:look.image.map{photos[$0] != nil} ?? false)
                                    
                            }.frame(height:max(150,min(viewport.size.width*1.25,viewport.size.height-220))).onTapGesture{detail=look}
                            Text(look.title).font(.system(size:22,design:.serif)).lineLimit(2);Text(look.seller+" · "+look.price).font(.subheadline).lineLimit(1)
                            if let rating=look.rating,look.reviews>0{Text("★ \(rating,specifier:"%.1f") · \(look.reviews) reviews").font(.caption).foregroundStyle(.secondary)}
                            HStack{
                                if look.tryId != nil {Button("Try on me"){selectedTry=look}.buttonStyle(.borderedProminent)}
                                Link(destination:look.link){Text("Shop").frame(maxWidth:.infinity,minHeight:28)}.buttonStyle(.bordered)
                            }
                        }.padding(6).background(.background,in:RoundedRectangle(cornerRadius:28)).shadow(color:.black.opacity(0.10),radius:8,y:3).contentShape(Rectangle())
                            .simultaneousGesture(DragGesture(minimumDistance:10).onChanged{v in
                                        guard !busy && !exiting else{return}
                                        offset=abs(v.translation.width)>abs(v.translation.height)*1.25 ? CGSize(width:v.translation.width,height:0) : .zero
                                    }.onEnded{v in
                                        let horizontal=abs(v.translation.width)>abs(v.translation.height)*1.25
                                        guard !exiting else{return}
                                        if !busy && horizontal && (viewport.size.width-24)>0 && abs(v.translation.width)>=(viewport.size.width-24)*guestSwipeFraction{
                                            let keep=v.translation.width>0
                                            if reduceMotion{vote(keep)}else{
                                                exiting=true
                                                withAnimation(.timingCurve(0.2,0.75,0.3,1,duration:0.26)){offset=CGSize(width:viewport.size.width*(keep ? 1.4 : -1.4),height:0)}
                                                Task { @MainActor in
                                                    try? await Task.sleep(for:.milliseconds(270))
                                                    if self.look?.id == look.id {vote(keep)};exiting=false
                                                }
                                            }
                                        }else{withAnimation(reduceMotion ? nil:.spring(response:0.32,dampingFraction:0.78)){offset = .zero}}
                                    })
                            .offset(x:reduceMotion ? 0:offset.width).rotationEffect(.degrees(reduceMotion ? 0:Double(max(-18,min(18,offset.width/max(1,viewport.size.width)*12)))))
                        }
                    }else if busy || paging {
                        GuestLoadingCard()
                    }else {
                        Text(status.isEmpty ? "No matching looks":status)
                        Button(page?.cursor != nil ? "More looks":"Try again"){search(next:page?.cursor != nil)}.buttonStyle(.borderedProminent)
                        if index>0{Button("Undo last choice"){undoVote()}}
                    }
                    if !status.isEmpty && look != nil{Text(status).font(.subheadline)}
                    if !busy && !paging && page?.cursor != nil && look != nil{Button("More looks"){search(next:true)}.buttonStyle(.bordered)}
    }
    @ViewBuilder private var discoverToolbar: some View {
                    HStack(spacing:8){
                        HStack(spacing:6){
                            TextField("Find your style",text:$query).submitLabel(.search).onSubmit{search()}
                            Button{search()}label:{Image(systemName:"magnifyingglass").frame(width:32,height:44)}.accessibilityLabel("Search")
                        }.padding(.horizontal,12).background(.secondary.opacity(0.12),in:Capsule())
                        Button{draft=activeFilters;brandInput="";filters=true}label:{
                            HStack(spacing:4){Image(systemName:"slider.horizontal.3");if activeFilters.count>0{Text("\(activeFilters.count)")}}
                                .frame(minWidth:44,minHeight:44).background(.secondary.opacity(0.12),in:Capsule())
                        }.buttonStyle(.plain).accessibilityLabel("Filters, \(activeFilters.count) active")
                        Button{
                            gridMode.toggle()
                            if gridMode{gridAnchor=look?.id}
                            else if let anchor=gridAnchor,let visible=page?.looks.firstIndex(where:{$0.id==anchor}){index=visible}
                        }label:{Image(systemName:gridMode ? "rectangle.stack":"square.grid.2x2").frame(width:44,height:44).background(.secondary.opacity(0.12),in:Capsule())}
                            .buttonStyle(.plain).accessibilityLabel(gridMode ? "Switch to Swipe":"Switch to Grid")
                    }.disabled(busy)
                    if !filterSummary.isEmpty{Text(filterSummary).font(.caption).foregroundStyle(.secondary).lineLimit(1)}
    }
    var body:some View {
        GeometryReader{viewport in
        ScrollView{
            VStack(alignment:.leading,spacing:12){
                cloudControls
                HStack{Text(showSaved ? "Your collection":(gridMode ? "Discover":"For you")).font(.system(size:30,design:.serif));Spacer();Button{if collectionOnly{onExplore()}else{localSaved.toggle()}}label:{if showSaved{Text("Back to looks")}else{Label("Collection (\(saved.count))",systemImage:"heart")}}.accessibilityLabel(showSaved ? "Back to looks":"Saved this session: \(saved.count)")}
                
                if showSaved{
                    collectionContent

                }else{
                    discoverToolbar
                    if gridMode{
                        gridContent
                    }else{
                        swipeContent(viewport: viewport)
                    }
                    HStack{Text("Verify at checkout").font(.caption).foregroundStyle(.secondary);Spacer();Button("Samples",action:onSamples).font(.caption)}
                }
            }
        }
        .scrollPosition(id:$gridAnchor)
        .safeAreaInset(edge:.bottom){
            if !gridMode && !showSaved && look != nil {
                HStack(spacing:12){
                    Button{undoVote()}label:{Label("Undo",systemImage:"arrow.uturn.backward").frame(minHeight:44)}.accessibilityLabel("Undo last swipe").disabled(index==0)
                    Spacer()
                    Button{vote(false)}label:{Label("Pass",systemImage:"xmark").frame(minHeight:44)}.buttonStyle(.bordered).accessibilityLabel("Pass this look")
                    Button{vote(true)}label:{Label("Like",systemImage:"heart.fill").frame(minHeight:44)}.buttonStyle(.borderedProminent).accessibilityLabel("Like and save this look")
                }.disabled(busy || exiting).padding(.vertical,6).background(.regularMaterial)
            }
        }
        }
        .task{
            if page==nil && !busy{restoreTaste();search()}
            while !Task.isCancelled{
                do{try await Task.sleep(for:.seconds(30))}catch{return}
                let now=Date()
                if let previous=page{
                    let expiredBefore=previous.looks.prefix(index).filter{$0.metadataExpired(at:now)}.count
                    let updated=previous.looks.filter{!$0.metadataExpired(at:now)}.map{$0.withoutExpiredPrice(at:now)}
                    if updated != previous.looks{page=GuestPage(looks:updated,cursor:previous.cursor);index=min(max(0,index-expiredBefore),updated.count)}
                }
                let refreshed=saved.filter{!$0.value.metadataExpired(at:now)}.mapValues{$0.withoutExpiredPrice(at:now)}
                if refreshed != saved{saved=refreshed}
                if let item=detail{if item.metadataExpired(at:now){detail=nil}else{let updated=item.withoutExpiredPrice(at:now);if updated != item{detail=updated}}}
                if let item=selectedTry{
                    if item.metadataExpired(at:now){selectedTry=nil}
                    else{let updated=item.withoutExpiredPrice(at:now);if updated != item{selectedTry=updated}}
                }
                if page?.looks.isEmpty != false && saved.isEmpty{retailers=[:]}
            }
        }
        .task(id:PhotoLoadKey(urls:photoURLs,retry:photoRetry)){
            let urls=photoURLs
            photos=photos.filter{urls.contains($0.key)}
            unavailable=unavailable.intersection(urls)
            let missing=Set(urls.filter{photos[$0]==nil && !unavailable.contains($0)})
            await withTaskGroup(of:(URL,UIImage?).self){group in
                for url in missing{group.addTask{(url,await loadGuestPhoto(url))}}
                for await (url,photo) in group{
                    guard !Task.isCancelled else{group.cancelAll();return}
                    if let photo{photos[url]=photo}else{unavailable.insert(url)}
                }
            }
        }
        .onChange(of:accountAccess){_,next in favoriteSync.reset(next);cloudGeneration=UUID();cloudJob?.cancel();cloudJob=nil;cloudBusy=false;cloudStatus=""}
        .onDisappear{cloudGeneration=UUID();cloudJob?.cancel();cloudJob=nil;cloudBusy=false;cloudStatus="";generation=UUID();work?.cancel();work=nil;busy=false;paging=false;page=nil;index=0;photos=[:];unavailable=[];tasteHistory=[];retailers=[:];localSaved=false}
        .sheet(item:$detail){item in
            GuestProductDetails(item:item,saved:saved[item.id] != nil,onSave:{
                if saved[item.id] != nil{saved.removeValue(forKey:item.id);syncItem(item.id,false);if let h=tasteHistory.lastIndex(where:{$0.id==item.id && $0.keep}){tasteHistory.remove(at:h)}}
                else{saved[item.id]=item;syncItem(item.id,true);tasteHistory.append(GuestTasteVote(id:item.id,tags:guestTasteTags(item),keep:true));if tasteHistory.count>200{tasteHistory.removeFirst()}};persistTaste()
            },onTry:{detail=nil;Task{@MainActor in try? await Task.sleep(for:.milliseconds(350));selectedTry=item}})
        }
        .sheet(item:$selectedTry){item in
            #if DEBUG
            NavigationStack {
                ScrollView { BetaTryOn(catalogId:item.tryId,catalogTitle:item.title+" · "+item.seller+" · "+item.options,samplePhoto:$samplePhoto).padding(20) }
                    .navigationTitle("Your mirror")
                    .toolbar { ToolbarItem(placement:.cancellationAction){Button("Done"){selectedTry=nil}} }
            }
            #else
            Text("Try-on is not available in this build.")
            #endif
        }
        .sheet(isPresented:$filters){
            VStack(alignment:.leading,spacing:12){
                HStack{Text("Filters").font(.title2.bold());Spacer();Button("Reset"){draft=GuestFilters();brandInput=""}}
                ScrollView{
                    VStack(alignment:.leading,spacing:16){
                        Text("Category").font(.headline)
                        LazyVGrid(columns:[GridItem(.adaptive(minimum:100),spacing:6)],alignment:.leading,spacing:6){
                            ForEach(guestCategories,id:\.self){c in chip(c.capitalized,selected:draft.category==c){draft.category=c}}
                        }
                        Divider()
                        Text("Brand").font(.headline)
                        Text("Brand search may include resale and related products.").font(.footnote).foregroundStyle(.secondary)
                        LazyVGrid(columns:[GridItem(.adaptive(minimum:135),spacing:6)],alignment:.leading,spacing:6){
                            chip("All brands",selected:draft.brand.isEmpty){draft.brand=""}
                            Menu(draft.brand.isEmpty ? "Choose brand":draft.brand){ForEach(brands.sorted().filter{brandInput.isEmpty || $0.localizedCaseInsensitiveContains(brandInput)},id:\.self){value in Button(value){draft.brand=value;brandInput=""}}}
                        }
                        TextField("Search or enter any brand",text:$brandInput)
                        Button("Select brand"){
                            let value=guestUTF16Prefix(brandInput.trimmingCharacters(in:.whitespacesAndNewlines),limit:60)
                            guard !value.isEmpty else{return}
                            if let existing=brands.first(where:{$0.caseInsensitiveCompare(value) == .orderedSame}){draft.brand=existing}
                            else{brands.append(value);draft.brand=value}
                            brandInput=""
                        }.disabled(brandInput.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                        Divider()
                        Text("Retailer").font(.headline)
                        chip("All retailers",selected:draft.shop.isEmpty){draft.shop=""}
                        ForEach(retailers.keys.sorted{(retailers[$0] ?? $0)<(retailers[$1] ?? $1)},id:\.self){domain in
                            chip(retailers[domain] ?? domain,selected:draft.shop==domain){draft.shop=domain}
                        }
                        TextField("Size",text:$draft.size);TextField("Color",text:$draft.color)
                        TextField("Maximum USD",text:$draft.budget).keyboardType(.numberPad)
                    }.textFieldStyle(.roundedBorder)
                }
                let validBudget=draft.budget.isEmpty || (Int(draft.budget).map{(1...99999).contains($0)} ?? false)
                if !validBudget{Text("Enter a valid whole-dollar budget.").font(.caption).foregroundStyle(.red)}
                Button{
                    let changed=draft != activeFilters
                    category=draft.category;brand=draft.brand;shop=draft.shop;color=String(draft.color.prefix(200));size=String(draft.size.prefix(200));budget=draft.budget
                    filters=false;if changed{search()}
                }label:{Text("Show products").frame(maxWidth:.infinity,minHeight:35)}
                    .buttonStyle(.borderedProminent).disabled(!validBudget || busy)
            }.padding(24).presentationDetents([.large])
        }
    }
    private func chip(_ title:String,selected:Bool,action:@escaping ()->Void)->some View{
        Button(action:action){Text(title).padding(.horizontal,14).frame(minHeight:44).background(selected ? Color.accentColor.opacity(0.23):Color.secondary.opacity(0.10),in:Capsule())}.buttonStyle(.plain).disabled(busy).accessibilityAddTraits(selected ? .isSelected:[])
    }
}

// A native indeterminate sweep; no invented percentages, with a reduced-motion alternative.
private struct GuestLoadingBar:View{
    let label:String
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var moving=false
    var body:some View{
        VStack(alignment:.leading,spacing:6){
            GeometryReader{geo in
                ZStack(alignment:.leading){
                    Capsule().fill(Color.accentColor.opacity(0.15))
                    Capsule().fill(LinearGradient(colors:[Color.accentColor.opacity(0.35),Color.accentColor],startPoint:.leading,endPoint:.trailing))
                        .frame(width:geo.size.width*0.35)
                        .offset(x:reduceMotion ? 0 : moving ? geo.size.width : -geo.size.width*0.35)
                }.clipShape(Capsule())
            }.frame(height:5)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .accessibilityElement(children:.ignore).accessibilityLabel(label)
        .onAppear{if !reduceMotion{withAnimation(.linear(duration:1.15).repeatForever(autoreverses:false)){moving=true}}}
        .onDisappear{moving=false}
    }
}
private struct GuestLoadingCard:View{
    var body:some View{
        VStack(alignment:.leading,spacing:10){
            RoundedRectangle(cornerRadius:20).fill(Color.secondary.opacity(0.12)).aspectRatio(4.0/5.0,contentMode:.fit)
            RoundedRectangle(cornerRadius:8).fill(Color.secondary.opacity(0.12)).frame(width:200,height:22)
            RoundedRectangle(cornerRadius:8).fill(Color.secondary.opacity(0.12)).frame(width:128,height:15)
            Capsule().fill(Color.accentColor.opacity(0.13)).frame(height:48)
        }.accessibilityHidden(true)
    }
}

private struct GuestGridSkeleton:View{
    var body:some View{
        VStack(alignment:.leading,spacing:6){
            RoundedRectangle(cornerRadius:16).fill(Color.secondary.opacity(0.12)).aspectRatio(4.0/5.0,contentMode:.fit)
            RoundedRectangle(cornerRadius:6).fill(Color.secondary.opacity(0.12)).frame(height:14)
            RoundedRectangle(cornerRadius:6).fill(Color.secondary.opacity(0.12)).frame(width:72,height:14)
        }.accessibilityHidden(true)
    }
}
private struct GuestGridCard:View{
    let item:GuestLook
    let saved:Bool
    let onSave:()->Void
    let onTry:()->Void
    let onDetails:()->Void
    @State private var photo:UIImage?
    @State private var complete=false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body:some View{
        VStack(alignment:.leading,spacing:5){
            Button(action:onDetails){
                ZStack{
                    Color.secondary.opacity(0.12)
                    if let photo{Image(uiImage:photo).resizable().scaledToFit().transition(.opacity)}
                    else if complete{Text("Photo unavailable").font(.caption).foregroundStyle(.secondary)}
                    else{ProgressView().tint(.accentColor).accessibilityLabel("Loading photo")}
                }.aspectRatio(4.0/5.0,contentMode:.fit).clipShape(RoundedRectangle(cornerRadius:16))
                    .animation(reduceMotion ? nil:.easeInOut(duration:0.2),value:photo != nil)
            }.buttonStyle(.plain).accessibilityLabel(item.title)
            Text(item.seller).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            Button(action:onDetails){Text(item.title).font(.subheadline).lineLimit(2).foregroundStyle(.primary)}
            HStack{Text(item.price).font(.subheadline);Spacer();Button(action:onSave){Image(systemName:saved ? "heart.fill":"heart").frame(minWidth:44,minHeight:44)}.buttonStyle(.plain).accessibilityLabel(saved ? "Remove saved look":"Save look")}
            if item.tryId != nil {Button("Try on",action:onTry).buttonStyle(.bordered)}
        }
        .task(id:item.image){
            complete=false;photo=nil
            if let url=item.image{let loaded=await loadGuestPhoto(url,width:540);guard !Task.isCancelled else{return};photo=loaded}
            complete=true
        }.onDisappear{photo=nil;complete=false}
    }
}



private struct GuestProductDetails:View{
    let item:GuestLook
    let saved:Bool
    let onSave:()->Void
    let onTry:()->Void
    @State private var photo:UIImage?
    @State private var complete=false
    @Environment(\.dismiss) private var dismiss
    var body:some View{
        NavigationStack{
            ScrollView{
                VStack(alignment:.leading,spacing:14){
                    ZStack{Color.secondary.opacity(0.1);if let photo{Image(uiImage:photo).resizable().scaledToFit()}else if complete{Text("Photo unavailable")}else{ProgressView()}}.aspectRatio(4.0/5.0,contentMode:.fit).clipShape(RoundedRectangle(cornerRadius:24))
                    Text(item.seller).font(.subheadline).foregroundStyle(.secondary)
                    Text(item.title).font(.system(size:28,design:.serif))
                    Text(item.price).font(.title2.bold())
                    if !item.options.isEmpty{Text(item.options)}
                    if let rating=item.rating,item.reviews>0{Text("★ \(rating,specifier:"%.1f") · \(item.reviews) reviews")}
                    Button(action:onSave){Label(saved ? "Saved · Remove":"Save to collection",systemImage:saved ? "heart.fill":"heart").frame(maxWidth:.infinity)}.buttonStyle(.bordered)
                    if item.tryId != nil{Button(action:onTry){Text("Try on me").frame(maxWidth:.infinity)}.buttonStyle(.bordered)}
                    Link(destination:item.link){Text("Shop this look").frame(maxWidth:.infinity)}.buttonStyle(.borderedProminent)
                    Text("Check current price and availability at the retailer.").font(.caption).foregroundStyle(.secondary)
                }.padding(20)
            }.navigationTitle("The details").navigationBarTitleDisplayMode(.inline).toolbar{ToolbarItem(placement:.cancellationAction){Button("Done"){dismiss()}}}
        }.task(id:item.image){if let url=item.image{photo=await loadGuestPhoto(url,width:900)};complete=true}
    }
}

private func guestCloudIds(_ access:String) async throws -> Set<String>{
    var ids=Set<String>();var cursors=Set<String>();var cursor:String?
    repeat{
        var components=URLComponents(string:guestOrigin+"/v1/account/collection")!
        if let cursor{components.queryItems=[URLQueryItem(name:"after",value:cursor)]}
        var request=URLRequest(url:components.url!)
        request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")
        let data=try await guestBytes(request,limit:200000)
        guard let root=try JSONSerialization.jsonObject(with:data) as? [String:Any],let rows=root["items"] as? [[String:Any]] else{throw GuestFailure(message:"Invalid collection")}
        for row in rows{guard let id=row["id"] as? String else{throw GuestFailure(message:"Invalid item")};ids.insert(id)}
        let next=root["next_cursor"] as? String
        guard next.map({cursors.insert($0).inserted}) ?? true else{throw GuestFailure(message:"Invalid cursor")}
        cursor=next
    }while cursor != nil
    return ids
}

private func guestWriteItem(_ access:String,_ id:String,_ keep:Bool) async throws{
    var components=URLComponents(string:guestOrigin+"/v1/account/collection/item")!
    components.queryItems=[URLQueryItem(name:"item",value:id)]
    var request=URLRequest(url:components.url!)
    request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")
    let data=try await guestBytes(request,limit:2048)
    guard let row=try JSONSerialization.jsonObject(with:data) as? [String:Any],let revision=row["revision"] as? Int,let saved=row["saved"] as? Bool else{throw GuestFailure(message:"Invalid collection")}
    if saved==keep{return}
    try Task.checkCancellation()
    request.httpMethod="PUT"
    request.setValue("application/json",forHTTPHeaderField:"Content-Type")
    request.httpBody=try JSONSerialization.data(withJSONObject:["saved":keep,"revision":revision])
    _=try await guestBytes(request,limit:2048)
}

@MainActor final class GuestFavoriteSync:ObservableObject{
    private struct Journal:Codable{let subject:String;let items:[String:Bool]}
    private var journal:[String:Bool]=[:]
    private var journalURL:URL{
        FileManager.default.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0].appendingPathComponent("favorite-pending-v1.json")
    }
    private func erase(){try? FileManager.default.removeItem(at:journalURL)}
    private func persist()->Bool{
        guard let subject=guestSyncSubject(access) else{return false}
        do{
            try FileManager.default.createDirectory(at:journalURL.deletingLastPathComponent(),withIntermediateDirectories:true)
            try JSONEncoder().encode(Journal(subject:subject,items:journal)).write(to:journalURL,options:[.atomic,.completeFileProtection])
            var url=journalURL;var values=URLResourceValues();values.isExcludedFromBackup=true;try url.setResourceValues(values)
            return true
        }catch{return false}
    }
    private func restore(){
        journal=[:]
        guard let data=try? Data(contentsOf:journalURL),let row=try? JSONDecoder().decode(Journal.self,from:data),row.subject==guestSyncSubject(access) else{erase();return}
        journal=row.items.filter{!$0.key.isEmpty && $0.key.utf8.count<=256}
        failed=journal
    }
    @Published var enabled=false
    @Published var status=""
    @Published private(set) var failed:[String:Bool]=[:]
    func retry(_ token:String?){let snapshot=failed;for (id,keep) in snapshot{enqueue(token,id,keep)}}
    private var access:String?
    private var epoch=UUID()
    private var tail:Task<Void,Never>?
    private var latest:[String:UUID]=[:]
    func reset(_ next:String?){
        guard access != next else{return}
        if let subject=guestSyncSubject(access),subject==guestSyncSubject(next){access=next;return}
        let previous=access
        epoch=UUID();tail?.cancel();tail=nil;access=next;enabled=false;status="";failed=[:];latest=[:];journal=[:]
        if previous != nil || next == nil{erase()}
        if next != nil{restore()}
    }
    func enqueue(_ token:String?,_ id:String,_ keep:Bool){
        guard enabled,let token,access==token else{return}
        let version=UUID();latest[id]=version
        journal[id]=keep
        guard persist() else{failed[id]=keep;status="Could not save pending change on device.";return}
        failed.removeValue(forKey:id)
        let previous=tail,generation=epoch
        tail=Task{@MainActor [weak self] in
            await previous?.value
            guard let self,!Task.isCancelled,self.epoch==generation,self.latest[id]==version,let current=self.access else{return}
            do{
                try await guestWriteItem(current,id,keep)
                if self.epoch==generation && self.latest[id]==version{self.latest.removeValue(forKey:id);self.journal.removeValue(forKey:id);if self.persist(){self.failed.removeValue(forKey:id);self.status="Cloud collection updated."}else{self.journal[id]=keep;self.failed[id]=keep;self.status="Cloud updated; local recovery record could not be cleared."}}
            }catch{if self.epoch==generation && self.latest[id]==version{self.latest.removeValue(forKey:id);self.failed[id]=keep;self.status="Cloud conflict or unavailable. Local change kept."}}
        }
    }
}

private func guestSyncSubject(_ token:String?) -> String?{
    guard let token else{return nil}
    let parts=token.split(separator:".");guard parts.count==3 else{return nil}
    var payload=String(parts[1]).replacingOccurrences(of:"-",with:"+").replacingOccurrences(of:"_",with:"/")
    payload += String(repeating:"=",count:(4-payload.count%4)%4)
    guard let data=Data(base64Encoded:payload),let row=(try? JSONSerialization.jsonObject(with:data)) as? [String:Any],let sub=row["sub"] as? String,UUID(uuidString:sub) != nil else{return nil}
    return sub
}
