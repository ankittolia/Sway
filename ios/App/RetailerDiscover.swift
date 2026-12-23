#if DEBUG
import SwiftUI
import PhotosUI
import UIKit
import ImageIO

private let retailOrigin = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev"
private let retailCategories = ["all","jackets","shirts","t-shirts","hoodies","sweaters","pants","shorts","skirts","dresses","jumpsuits"]
private struct RetailFailure: LocalizedError {
    let message:String
    var errorDescription:String? { message }
}
private struct RetailLook: Identifiable {
    let id:String
    let title:String
    let seller:String
    let domain:String
    let price:String
    let options:String
    let link:URL
    let image:URL?
    let tryId:String?
}
private struct RetailPage { let looks:[RetailLook]; let cursor:String? }
private struct RetailSample { let bytes:Data; let image:UIImage }
private func validRetailToken(_ token:String)->Bool { (32...256).contains(token.count) && !token.contains(where:{$0.isWhitespace}) }
private func safeRetailURL(_ raw:String?)->URL? {
    guard let raw,raw.count<=4096,let c=URLComponents(string:raw),c.scheme=="https",c.user==nil,c.password==nil,c.port==nil,let host=c.host,!host.isEmpty else{return nil}
    return c.url
}
private final class NoRetailRedirect:NSObject,URLSessionTaskDelegate {
    func urlSession(_ session:URLSession,task:URLSessionTask,willPerformHTTPRedirection response:HTTPURLResponse,newRequest request:URLRequest,completionHandler:@escaping (URLRequest?)->Void){completionHandler(nil)}
}
private func retailBytes(_ request:URLRequest,limit:Int,image:Bool=false) async throws -> Data {
    let config=URLSessionConfiguration.ephemeral
    config.httpShouldSetCookies=false;config.httpCookieStorage=nil;config.urlCache=nil
    config.requestCachePolicy = .reloadIgnoringLocalCacheData
    config.timeoutIntervalForRequest=request.timeoutInterval;config.timeoutIntervalForResource=request.timeoutInterval
    let session=URLSession(configuration:config,delegate:NoRetailRedirect(),delegateQueue:nil)
    defer{session.invalidateAndCancel()}
    let (stream,response)=try await session.bytes(for:request)
    guard let http=response as? HTTPURLResponse else{throw RetailFailure(message:"Unexpected response.")}
    switch http.statusCode {
    case 200: break
    case 401: throw RetailFailure(message:"Check your developer access code.")
    case 403: throw RetailFailure(message:"This garment is not approved for try-on.")
    case 429: throw RetailFailure(message:"Service busy. Try again shortly.")
    case 503: throw RetailFailure(message:"Developer service is paused or disabled.")
    default: throw RetailFailure(message:"Unable to complete request.")
    }
    if image, !["image/jpeg","image/png","image/webp"].contains(response.mimeType ?? ""){throw RetailFailure(message:"Unexpected image format.")}
    guard response.expectedContentLength <= Int64(limit) else{throw RetailFailure(message:"Response too large.")}
    var data=Data()
    for try await byte in stream { if data.count>=limit{throw RetailFailure(message:"Response too large.")};data.append(byte) }
    return data
}
private func retailThumbnail(_ bytes:Data,max:Int=1600)->UIImage? {
    guard let source=CGImageSourceCreateWithData(bytes as CFData,nil),
          let cg=CGImageSourceCreateThumbnailAtIndex(source,0,[kCGImageSourceCreateThumbnailFromImageAlways:true,kCGImageSourceCreateThumbnailWithTransform:true,kCGImageSourceThumbnailMaxPixelSize:max] as CFDictionary) else{return nil}
    return UIImage(cgImage:cg)
}
private func retailPage(token:String,params:[String:String]) async throws -> RetailPage{
    var url=URLComponents(string:retailOrigin+"/v1/catalog/search")!
    url.queryItems=params.filter{!$0.value.isEmpty}.map{URLQueryItem(name:$0.key,value:$0.value)}
    guard let endpoint=url.url else{throw RetailFailure(message:"Invalid search.")}
    var request=URLRequest(url:endpoint,timeoutInterval:25);request.setValue("Bearer "+token,forHTTPHeaderField:"Authorization")
    let data=try await retailBytes(request,limit:2_000_000)
    guard let root=try JSONSerialization.jsonObject(with:data) as? [String:Any],root["source"] as? String=="shopify",let products=root["products"] as? [[String:Any]] else{throw RetailFailure(message:"Unexpected catalog source.")}
    var looks:[RetailLook]=[];var seen=Set<String>()
    for p in products.prefix(20){
        guard let pid=p["id"] as? String,let title=p["title"] as? String,let offers=p["offers"] as? [[String:Any]] else{continue}
        for o in offers.prefix(50){
            guard let oid=o["id"] as? String,let seller=o["seller"] as? [String:Any],let name=seller["name"] as? String,let domain=seller["domain"] as? String,let link=safeRetailURL(o["url"] as? String),let price=o["price"] as? [String:Any],let amount=price["amount"] as? Int,let currency=price["currency"] as? String else{continue}
            let id="\(pid):\(domain):\(oid)";guard seen.insert(id).inserted else{continue}
            let optionText=(o["options"] as? [[String:Any]] ?? []).compactMap{opt->String? in guard let n=opt["name"] as? String,let v=opt["label"] as? String else{return nil};return n+": "+v}.joined(separator:" · ")
            let image=safeRetailURL(o["image_url"] as? String) ?? safeRetailURL(p["image_url"] as? String)
            let key=(o["try_on_id"] as? String).flatMap{$0.range(of:"^[A-Za-z0-9_-]{1,80}$",options:.regularExpression) == nil ? nil:$0}
            let formatter=NumberFormatter();formatter.numberStyle = .currency;formatter.currencyCode=currency
            let label=formatter.string(from:NSNumber(value:Double(amount)/100)) ?? "\(currency) \(Double(amount)/100)"
            looks.append(RetailLook(id:id,title:title,seller:name,domain:domain,price:label,options:optionText,link:link,image:image,tryId:key))
        }
    }
    return RetailPage(looks:looks,cursor:root["next_cursor"] as? String)
}
private func retailRender(token:String,item:String,person:Data) async throws -> UIImage{
    guard validRetailToken(token),person.count<=2_000_000,item.range(of:"^[A-Za-z0-9_-]{1,80}$",options:.regularExpression) != nil else{throw RetailFailure(message:"Invalid preview request.")}
    let boundary="sway-"+UUID().uuidString;var body=Data()
    func text(_ s:String){body.append(contentsOf:s.utf8)}
    func field(_ key:String,_ val:String){text("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(key)\"\r\n\r\n\(val)\r\n")}
    field("sample_consent","true");field("catalog_item",item)
    text("--\(boundary)\r\nContent-Disposition: form-data; name=\"person\"; filename=\"sample.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
    body.append(person);text("\r\n--\(boundary)--\r\n")
    var request=URLRequest(url:URL(string:retailOrigin+"/v1/try-on")!,timeoutInterval:195)
    request.httpMethod="POST";request.setValue("Bearer "+token,forHTTPHeaderField:"Authorization");request.setValue("multipart/form-data; boundary="+boundary,forHTTPHeaderField:"Content-Type");request.httpBody=body
    let data=try await retailBytes(request,limit:8_000_000,image:true)
    guard let image=retailThumbnail(data) else{throw RetailFailure(message:"Could not decode preview.")}
    return image
}
private struct RetailImage:View {
    let look:RetailLook
    @State private var image:UIImage?
    @State private var loading=true
    var body:some View {
        ZStack{
            Color.secondary.opacity(0.1)
            if let image{Image(uiImage:image).resizable().scaledToFit()}
            else if loading{Text("Loading photo…").font(.caption).foregroundStyle(.secondary)}
            else{Text("Retailer image unavailable").foregroundStyle(.secondary)}
        }.clipShape(RoundedRectangle(cornerRadius:18))
            .task(id:look.image){
                image=nil;loading=false
                guard let url=look.image,url.host=="cdn.shopify.com" else{return}
                loading=true;defer{if !Task.isCancelled{loading=false}}
                if let bytes=try? await retailBytes(URLRequest(url:url,timeoutInterval:20),limit:8_000_000,image:true),!Task.isCancelled{image=retailThumbnail(bytes)}
            }.accessibilityLabel(look.title+" product photo")
    }
}
struct RetailerDiscover:View {
    let onClose:()->Void
    @State private var token=""
    @State private var query=""
    @State private var retailer=""
    @State private var category="all"
    @State private var color=""
    @State private var size=""
    @State private var budget=""
    @State private var filters=false
    @State private var cardOffset=CGSize.zero
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var page:RetailPage?
    @State private var applied:[String:String]=[:]
    @State private var index=0
    @State private var saved=Set<String>()
    @State private var loved=Set<String>()
    @State private var showSaved=false
    @State private var selected:RetailLook?
    @State private var sample:RetailSample?
    @State private var picker:PhotosPickerItem?
    @State private var consent=false
    @State private var result:UIImage?
    @State private var cache:[String:UIImage]=[:]
    @State private var busy=false
    @State private var status=""
    @State private var work:Task<Void,Never>?
    @State private var expiry=UUID()
    @State private var generation=UUID()
    private var look:RetailLook? { guard let page,page.looks.indices.contains(index) else{return nil};return page.looks[index] }
    private func clearPage(){
        generation=UUID();work?.cancel();work=nil;busy=false;page=nil;index=0;saved=[];loved=[];selected=nil;result=nil;cache=[:];showSaved=false;expiry=UUID()
    }
    private func clearPhoto(){sample=nil;picker=nil;consent=false;cache=[:];result=nil}
    private func search(next:Bool=false){
        guard !busy,validRetailToken(token) else{return}
        var params:[String:String]
        if next{guard let cursor=page?.cursor else{return};params=applied;params["cursor"]=cursor}
        else{
            let dollars=Int(budget)
            if !budget.isEmpty && !(dollars.map{(1...99999).contains($0)} ?? false){status="Enter a valid whole-dollar budget.";return}
            params=["q":String(query.prefix(120)),"category":category,"shop":String(retailer.prefix(253)),"color":String(color.prefix(40)),"size":String(size.prefix(40)),"max_price_cents":dollars.map{String($0*100)} ?? "","limit":"12"]
        }
        clearPage();busy=true;status="Finding looks…";let id=generation
        work=Task{@MainActor in
            defer{if generation==id{busy=false}}
            do{let value=try await retailPage(token:token,params:params);guard !Task.isCancelled,generation==id else{return};page=value;params.removeValue(forKey:"cursor");applied=params;expiry=UUID();status=value.looks.isEmpty ? "No matching products.":""}
            catch{if !Task.isCancelled,generation==id{status=(error as? RetailFailure)?.message ?? "Catalog unavailable. Try again."}}
        }
    }
    private func vote(_ keep:Bool,love:Bool=false){guard !busy,let look else{return};if keep{saved.insert(look.id)};if love{loved.insert(look.id)};cardOffset = .zero;index+=1;UIImpactFeedbackGenerator(style:.soft).impactOccurred()}
    private func undo(){if index>0{index-=1;if let look{saved.remove(look.id);loved.remove(look.id)}}}
    private func openMirror(_ look:RetailLook){guard let id=look.tryId else{return};selected=look;result=cache[id];status="";if result==nil{generate(look)}}
    private func generate(_ look:RetailLook){
        guard !busy,consent,let sample,let item=look.tryId,validRetailToken(token) else{return}
        if let cached=cache[item]{result=cached;return}
        busy=true;status="Creating your look…";let id=generation
        work=Task{@MainActor in
            defer{if generation==id{busy=false}}
            do{let image=try await retailRender(token:token,item:item,person:sample.bytes);guard !Task.isCancelled,generation==id else{return};if cache.count>=3,let first=cache.keys.first{cache.removeValue(forKey:first)};cache[item]=image;result=image;status=""}
            catch{if !Task.isCancelled,generation==id{status=(error as? RetailFailure)?.message ?? "Preview unavailable. Try again."}}
        }
    }
    var body:some View {
        ScrollView{
            VStack(alignment:.leading,spacing:12){
                HStack{Text(selected==nil ? "Shop retailers":"Your mirror").font(.system(size:30,design:.serif));Spacer();Button("Back"){if selected != nil{selected=nil;result=nil;status=""}else{onClose()}}.disabled(busy)}
                if let selected{mirror(selected)}else{discover}
                if busy{ProgressView().frame(maxWidth:.infinity)}
                if !status.isEmpty{Text(status).font(.subheadline)}
                Text("Listings, sample and results are in memory only. Leaving this screen clears the developer session.").font(.caption).foregroundStyle(.secondary)
            }
        }.sheet(isPresented:$filters) {
            ScrollView {
                VStack(alignment:.leading,spacing:16) {
                    Text("Refine your search").font(.title2.weight(.semibold))
                    TextField("Retailer domain",text:$retailer).textInputAutocapitalization(.never)
                    TextField("Size",text:$size)
                    TextField("Color",text:$color)
                    TextField("Maximum USD",text:$budget).keyboardType(.numberPad)
                    Button("Done"){filters=false}.buttonStyle(.borderedProminent).frame(maxWidth:.infinity)
                }.textFieldStyle(.roundedBorder).padding(24)
            }.presentationDetents([.medium,.large]).presentationDragIndicator(.visible)
        }.onDisappear{clearPage();clearPhoto();token=""}
        .task(id:expiry){guard page != nil else{return};do{try await Task.sleep(for:.seconds(300));clearPage();status="Listings expired. Search again."}catch{}}
        .task(id:picker){
            guard let picker else{return}
            sample=nil;consent=false;cache=[:];result=nil;busy=true
            let id=generation
            defer{if !Task.isCancelled && generation==id{busy=false}}
            do{
                guard let data=try await picker.loadTransferable(type:Data.self),data.count<=20_000_000,let image=retailThumbnail(data,max:1200),let jpeg=image.jpegData(compressionQuality:0.8),jpeg.count<=2_000_000 else{throw RetailFailure(message:"Could not resize sample photo.")}
                guard !Task.isCancelled,generation==id else{return};sample=RetailSample(bytes:jpeg,image:image);status=""
            }catch{if !Task.isCancelled,generation==id{status="Could not load sample photo."}}
        }
    }
    private var discover:some View {
        VStack(alignment:.leading,spacing:10){
            Text("Developer preview · live Shopify listings").font(.caption).foregroundStyle(.secondary)
            SecureField("Developer access code",text:$token).textFieldStyle(.roundedBorder).disabled(busy)
                .onChange(of:token){_,_ in clearPage();clearPhoto();status=""}
            HStack { Image(systemName:"magnifyingglass");TextField("Find your next look",text:$query).submitLabel(.search).onSubmit{search()} }.padding(14).background(.secondary.opacity(0.12),in:Capsule()).disabled(busy)
            ScrollView(.horizontal,showsIndicators:false){HStack{ForEach(retailCategories,id:\.self){c in Button { category=c } label: { Text(c.capitalized).padding(.horizontal,15).frame(minHeight:44).background(category==c ? Color.accentColor.opacity(0.23):Color.secondary.opacity(0.10),in:Capsule()) }.buttonStyle(.plain).accessibilityAddTraits(category==c ? .isSelected:[]).disabled(busy)}}}
            Button { filters=true } label: { Label("Filters · retailer, size, color & budget",systemImage:"slider.horizontal.3") }.buttonStyle(.bordered).buttonBorderShape(.capsule).disabled(busy)
            Button { search() } label: { Text("Find looks").frame(maxWidth:.infinity,minHeight:32) }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule).disabled(busy || !validRetailToken(token))
            if let page,!page.looks.isEmpty{
                ScrollView(.horizontal,showsIndicators:false){HStack{ForEach(Array(Set(page.looks.map(\.domain))).sorted(),id:\.self){domain in Button(domain){retailer=domain;search()}.buttonStyle(.bordered).disabled(busy)}}}
                Button("Saved this page · \(saved.count)"){showSaved.toggle()}
                if showSaved{ForEach(page.looks.filter{saved.contains($0.id)}){item in Button((loved.contains(item.id) ? "★ ":"")+item.title+" · "+item.seller){index=page.looks.firstIndex(where:{$0.id==item.id}) ?? 0;showSaved=false}.disabled(busy)}}
            }
            if let look{
                VStack(alignment:.leading,spacing:10){
                    RetailImage(look:look).aspectRatio(4.0/5.0,contentMode:.fit)
                        .offset(reduceMotion ? .zero : cardOffset).rotationEffect(.degrees(reduceMotion ? 0:Double(cardOffset.width/45)))
                        .gesture(DragGesture(minimumDistance:25).onChanged{v in if !busy{cardOffset=v.translation}}.onEnded{v in
                            if v.translation.height < -100 && abs(v.translation.height)>abs(v.translation.width){vote(true,love:true)}else if v.translation.width>90{vote(true)}else if v.translation.width < -90{vote(false)}
                            withAnimation(reduceMotion ? nil:.spring(response:0.3,dampingFraction:0.8)){cardOffset = .zero}
                        })
                    Text(look.title).font(.system(size:27,design:.serif));Text(look.seller+" · "+look.price);Text(look.options).font(.caption)
                    Button("Try on me"){openMirror(look)}.buttonStyle(.borderedProminent) .buttonBorderShape(.capsule).disabled(busy || look.tryId==nil)
                    if look.tryId==nil{Text("Not yet approved for AI try-on.").font(.caption)}
                    Link("View at retailer",destination:look.link)
                }.padding(12).background(.secondary.opacity(0.1),in:RoundedRectangle(cornerRadius:24))
                HStack{Button("Undo"){undo()}.disabled(index==0);Spacer();Button("Pass"){vote(false)};Button("Save"){vote(true)}.buttonStyle(.borderedProminent);Button("Love"){vote(true,love:true)}}.disabled(busy)
            }else if index>0{Text("You've reviewed this page.");Button("Undo"){undo()}.disabled(busy)}
            if page?.cursor != nil{Button("Next results"){search(next:true)}.buttonStyle(.bordered).disabled(busy)}
        }
    }
    private func mirror(_ item:RetailLook)->some View{
        VStack(alignment:.leading,spacing:12){
            Text(item.title+" · "+item.seller);RetailImage(look:item).frame(height:120)
            Text("Use a licensed or synthetic sample only. Do not upload personal photos. Sample and authorized garment are sent to Hugging Face.")
            PhotosPicker(selection:$picker,matching:.images){Text(sample==nil ? "Choose sample photo":"Replace sample")}.buttonStyle(.borderedProminent).disabled(busy)
            Toggle("I have permission and consent to cloud processing.",isOn:$consent).disabled(busy).onChange(of:consent){_,allowed in if !allowed{cache=[:];result=nil}}
            Button("Generate preview"){generate(item)}.buttonStyle(.borderedProminent).disabled(busy || !consent || sample==nil)
            HStack(alignment:.top){VStack{Text("Original").font(.caption);if let sample{Image(uiImage:sample.image).resizable().scaledToFit().frame(height:245)}}.frame(maxWidth:.infinity);VStack{Text("AI preview").font(.caption);if let result{Image(uiImage:result).resizable().scaledToFit().frame(height:245)}}.frame(maxWidth:.infinity)}
            Text("Appearance only · not a size or fit measurement.").font(.caption)
            Button("Remove photo and results",role:.destructive){clearPhoto()}.disabled(busy)
        }
    }
}
#endif
