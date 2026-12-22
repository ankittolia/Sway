import SwiftUI
import UIKit
import ImageIO

private let guestOrigin = "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev"
private let guestCategories = ["all","jackets","shirts","t-shirts","pants","hats","sunglasses","shoes","dresses"]
private struct GuestFailure: LocalizedError {
    let message:String
    var errorDescription:String? { message }
}
private struct GuestLook: Identifiable {
    let id:String
    let title:String
    let seller:String
    let domain:String
    let price:String
    let options:String
    let link:URL
    let image:URL?
}
private struct GuestPage { let looks:[GuestLook]; let cursor:String? }
private func safeGuestURL(_ raw:String?)->URL? {
    guard let raw,raw.count<=4096,let c=URLComponents(string:raw),c.scheme=="https",c.user==nil,c.password==nil,c.port==nil,let host=c.host,!host.isEmpty else{return nil}
    return c.url
}
private final class NoGuestRedirect:NSObject,URLSessionTaskDelegate {
    func urlSession(_ session:URLSession,task:URLSessionTask,willPerformHTTPRedirection response:HTTPURLResponse,newRequest request:URLRequest,completionHandler:@escaping (URLRequest?)->Void){completionHandler(nil)}
}
private func guestBytes(_ request:URLRequest,limit:Int,image:Bool=false) async throws -> Data {
    let config=URLSessionConfiguration.ephemeral
    config.httpShouldSetCookies=false;config.httpCookieStorage=nil;config.urlCache=nil
    config.requestCachePolicy = .reloadIgnoringLocalCacheData
    config.timeoutIntervalForRequest=request.timeoutInterval;config.timeoutIntervalForResource=request.timeoutInterval
    let session=URLSession(configuration:config,delegate:NoGuestRedirect(),delegateQueue:nil)
    defer{session.invalidateAndCancel()}
    let (stream,response)=try await session.bytes(for:request)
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
    for try await byte in stream { if data.count>=limit{throw GuestFailure(message:"Response too large.")};data.append(byte) }
    return data
}
private func guestThumbnail(_ bytes:Data,max:Int=1600)->UIImage? {
    guard let source=CGImageSourceCreateWithData(bytes as CFData,nil),
          let cg=CGImageSourceCreateThumbnailAtIndex(source,0,[kCGImageSourceCreateThumbnailFromImageAlways:true,kCGImageSourceCreateThumbnailWithTransform:true,kCGImageSourceThumbnailMaxPixelSize:max] as CFDictionary) else{return nil}
    return UIImage(cgImage:cg)
}
private func guestPage(params:[String:String]) async throws -> GuestPage{
    var url=URLComponents(string:guestOrigin+"/v1/discover")!
    url.queryItems=params.filter{!$0.value.isEmpty}.map{URLQueryItem(name:$0.key,value:$0.value)}
    guard let endpoint=url.url else{throw GuestFailure(message:"Invalid search.")}
    let request=URLRequest(url:endpoint,timeoutInterval:25)
    let data=try await guestBytes(request,limit:2_000_000)
    guard let root=try JSONSerialization.jsonObject(with:data) as? [String:Any],root["source"] as? String=="shopify",let products=root["products"] as? [[String:Any]] else{throw GuestFailure(message:"Unexpected catalog source.")}
    var looks:[GuestLook]=[];var seen=Set<String>()
    for p in products.prefix(20){
        guard let pid=p["id"] as? String,let title=p["title"] as? String,let offers=p["offers"] as? [[String:Any]] else{continue}
        for o in offers.prefix(50){
            guard let oid=o["id"] as? String,let seller=o["seller"] as? [String:Any],let name=seller["name"] as? String,let domain=seller["domain"] as? String,let link=safeGuestURL(o["url"] as? String),let price=o["price"] as? [String:Any],let amount=price["amount"] as? Int,let currency=price["currency"] as? String else{continue}
            let id="\(pid):\(domain):\(oid)";guard seen.insert(id).inserted else{continue}
            let optionText=(o["options"] as? [[String:Any]] ?? []).compactMap{opt->String? in guard let n=opt["name"] as? String,let v=opt["label"] as? String else{return nil};return n+": "+v}.joined(separator:" · ")
            let image=safeGuestURL(o["image_url"] as? String) ?? safeGuestURL(p["image_url"] as? String)
            let formatter=NumberFormatter();formatter.numberStyle = .currency;formatter.currencyCode=currency
            let label=formatter.string(from:NSNumber(value:Double(amount)/100)) ?? "\(currency) \(Double(amount)/100)"
            looks.append(GuestLook(id:id,title:title,seller:name,domain:domain,price:label,options:optionText,link:link,image:image))
        }
    }
    return GuestPage(looks:looks,cursor:root["next_cursor"] as? String)
}

struct GuestDiscover:View {
    let onSamples:()->Void
    @State private var query=""
    @State private var category="all"
    @State private var shop=""
    @State private var size=""
    @State private var color=""
    @State private var budget=""
    @State private var filters=false
    @State private var page:GuestPage?
    @State private var index=0
    @State private var applied:[String:String]=[:]
    @State private var busy=false
    @State private var status=""
    @State private var retailers:[String:String]=[:]
    @State private var saved:[String:GuestLook]=[:]
    @State private var showSaved=false
    @State private var photos:[URL:UIImage]=[:]
    @State private var unavailable=Set<URL>()
    @State private var work:Task<Void,Never>?
    @State private var generation=UUID()
    @State private var offset=CGSize.zero
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var look:GuestLook? {guard let page,page.looks.indices.contains(index) else{return nil};return page.looks[index]}
    private var photoURLs:[URL] {guard let page else{return []};return Array(page.looks.dropFirst(index).prefix(3).compactMap(\.image))}
    private func search(next:Bool=false){
        guard !busy else{return}
        var params:[String:String]
        if next{guard let cursor=page?.cursor else{return};params=applied;params["cursor"]=cursor}
        else{
            let dollars=Int(budget)
            if !budget.isEmpty && !(dollars.map{(1...99999).contains($0)} ?? false){status="Enter a valid whole-dollar budget.";return}
            params=["q":String(query.prefix(120)),"category":category,"shop":shop,"size":String(size.prefix(40)),"color":String(color.prefix(40)),"max_price_cents":dollars.map{String($0*100)} ?? "","limit":"12"]
            page=nil;index=0;photos=[:];unavailable=[]
        }
        work?.cancel();generation=UUID();let id=generation;busy=true;status=""
        work=Task{@MainActor in
            defer{if generation==id{busy=false}}
            do{
                let value=try await guestPage(params:params)
                guard !Task.isCancelled,generation==id else{return}
                for item in value.looks where retailers.count<80 || retailers[item.domain] != nil {retailers[item.domain]=item.seller}
                let previous=page
                var seen=Set<String>()
                let combined=((next ? previous?.looks ?? [] : [])+value.looks).filter{seen.insert($0.id).inserted}
                let drop=min(max(0,combined.count-120),index)
                page=GuestPage(looks:Array(combined.dropFirst(drop)),cursor:next && value.cursor==previous?.cursor ? nil:value.cursor)
                index=max(0,index-drop);params.removeValue(forKey:"cursor");applied=params
                if value.looks.isEmpty{status="No more matching products."}
                else if index>=combined.count-drop{status="No new products. Try another category."}
            }catch{if !Task.isCancelled,generation==id{status=(error as? GuestFailure)?.message ?? "Couldn't load products. Try again."}}
        }
    }
    private func vote(_ keep:Bool){
        guard !busy,let look else{return}
        if keep && (saved.count<100 || saved[look.id] != nil){saved[look.id]=look}
        offset = .zero;index+=1;UIImpactFeedbackGenerator(style:.soft).impactOccurred()
        if index >= (page?.looks.count ?? 0),page?.cursor != nil{search(next:true)}
    }
    var body:some View {
        ScrollView{
            VStack(alignment:.leading,spacing:12){
                HStack{Text("Discover").font(.system(size:30,design:.serif));Spacer();Button(showSaved ? "Back to looks":"Saved this session · \(saved.count)"){showSaved.toggle()}}
                if showSaved{
                    if saved.isEmpty{Text("Save a look to revisit it here.")}
                    ForEach(saved.values.sorted{$0.title<$1.title}){item in
                        HStack{Text(item.title+" · "+item.seller);Spacer();Link("Shop",destination:item.link);Button("Remove"){saved.removeValue(forKey:item.id)}}
                    }
                }else{
                    HStack{Image(systemName:"magnifyingglass");TextField("Find your next look",text:$query).submitLabel(.search).onSubmit{search()}}.padding(14).background(.secondary.opacity(0.12),in:Capsule()).disabled(busy)
                    HStack{Button("Search"){search()}.buttonStyle(.borderedProminent);Button{filters=true}label:{Label("Filters",systemImage:"slider.horizontal.3")}.buttonStyle(.bordered)}.disabled(busy)
                    ScrollView(.horizontal,showsIndicators:false){HStack{ForEach(guestCategories,id:\.self){c in chip(c.capitalized,selected:category==c){category=c;search()}}}}
                    if !retailers.isEmpty{
                        ScrollView(.horizontal,showsIndicators:false){HStack{chip("All retailers",selected:shop.isEmpty){shop="";search()};ForEach(retailers.keys.sorted{(retailers[$0] ?? $0)<(retailers[$1] ?? $1)},id:\.self){domain in chip(retailers[domain] ?? domain,selected:shop==domain){shop=domain;search()}}}}
                    }
                    if busy{ProgressView().frame(maxWidth:.infinity)}
                    if let look{
                        VStack(alignment:.leading,spacing:10){
                            ZStack{
                                Color.secondary.opacity(0.1)
                                if let url=look.image,let photo=photos[url]{Image(uiImage:photo).resizable().scaledToFit()}
                                else{Text(look.image.map{unavailable.contains($0) ? "Retailer photo unavailable":"Loading photo…"} ?? "Retailer photo unavailable").font(.caption).foregroundStyle(.secondary)}
                            }.aspectRatio(4.0/5.0,contentMode:.fit).clipShape(RoundedRectangle(cornerRadius:20))
                            .offset(reduceMotion ? .zero:offset).rotationEffect(.degrees(reduceMotion ? 0:Double(offset.width/45)))
                            .gesture(DragGesture(minimumDistance:25).onChanged{v in if !busy{offset=v.translation}}.onEnded{v in
                                if v.translation.height < -100 && abs(v.translation.height)>abs(v.translation.width){vote(true)}else if v.translation.width>90{vote(true)}else if v.translation.width < -90{vote(false)}
                                withAnimation(reduceMotion ? nil:.spring()){offset = .zero}
                            })
                            Text(look.title).font(.system(size:25,design:.serif));Text(look.seller+" · "+look.price)
                            if !look.options.isEmpty{Text(look.options).font(.caption)}
                            Link(destination:look.link){Text("Shop at retailer").frame(maxWidth:.infinity,minHeight:34)}.buttonStyle(.borderedProminent)
                        }.padding(12).background(.secondary.opacity(0.1),in:RoundedRectangle(cornerRadius:24))
                        HStack{Button("Undo"){if index>0{index-=1;if let look{saved.removeValue(forKey:look.id)}}}.disabled(index==0);Spacer();Button("Pass"){vote(false)};Button("Save"){vote(true)}.buttonStyle(.borderedProminent)}.disabled(busy)
                    }else if !busy {
                        Text(status.isEmpty ? "No matching looks":status)
                        Button("Try again"){search(next:page?.cursor != nil)}.buttonStyle(.borderedProminent)
                        if index>0{Button("Undo last choice"){index-=1;if let look{saved.removeValue(forKey:look.id)}}}
                    }
                    if !status.isEmpty && look != nil{Text(status).font(.subheadline)}
                    if !busy && page?.cursor != nil{Button("More looks"){search(next:true)}.buttonStyle(.bordered)}
                    Text("Live retailer listings · verify price and availability at checkout.").font(.caption).foregroundStyle(.secondary)
                    Button("Explore sample collection",action:onSamples)
                }
            }
        }
        .task{
            if page==nil && !busy{search()}
            while !Task.isCancelled{
                do{try await Task.sleep(for:.seconds(300))}catch{return}
                generation=UUID();work?.cancel();busy=false;saved=[:];retailers=[:];page=nil;index=0;photos=[:];unavailable=[];showSaved=false;search()
            }
        }
        .task(id:photoURLs){
            let urls=photoURLs
            photos=photos.filter{urls.contains($0.key)}
            unavailable=unavailable.intersection(urls)
            for url in urls where photos[url]==nil && !unavailable.contains(url){
                if url.host=="cdn.shopify.com",let data=try? await guestBytes(URLRequest(url:url,timeoutInterval:20),limit:8_000_000,image:true),!Task.isCancelled,let photo=guestThumbnail(data){photos[url]=photo}
                else if !Task.isCancelled{unavailable.insert(url)}
            }
        }
        .onDisappear{generation=UUID();work?.cancel();work=nil;busy=false;page=nil;index=0;photos=[:];unavailable=[];saved=[:];retailers=[:];showSaved=false}
        .sheet(isPresented:$filters){
            VStack(alignment:.leading,spacing:16){
                Text("Refine your looks").font(.title2.weight(.semibold))
                TextField("Size",text:$size);TextField("Color",text:$color);TextField("Maximum USD",text:$budget).keyboardType(.numberPad)
                Button("Show looks"){filters=false;search()}.buttonStyle(.borderedProminent)
            }.padding(24).textFieldStyle(.roundedBorder).presentationDetents([.medium,.large])
        }
    }
    private func chip(_ title:String,selected:Bool,action:@escaping ()->Void)->some View{
        Button(action:action){Text(title).padding(.horizontal,14).frame(minHeight:44).background(selected ? Color.accentColor.opacity(0.23):Color.secondary.opacity(0.10),in:Capsule())}.buttonStyle(.plain).disabled(busy).accessibilityAddTraits(selected ? .isSelected:[])
    }
}
