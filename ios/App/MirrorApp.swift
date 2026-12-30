import SwiftUI
import Security
import CryptoKit
import AuthenticationServices
import GoogleSignIn
import PhotosUI
import UIKit
import MirrorShared

@main struct MirrorApp: App {
    var body: some Scene { WindowGroup { SwayView().onOpenURL { url in _ = GIDSignIn.sharedInstance.handle(url) } } }
}

struct SwayView: View {
    @State private var session = Session()
    @AppStorage("sway.discovery.v1") private var snapshot = ""
    @AppStorage("sway.light") private var light = false
    @AppStorage("shopping_audience") private var audience = "All"
    @AppStorage("sway.welcome.seen.v1") private var welcomeSeen = false
    @State private var revision = 0
    @State private var destination = "Discover"
    @State private var accountToken:String?
    @StateObject private var favoriteSync=GuestFavoriteSync()
    @State private var accountBusy=false
    @State private var accountMessage=""
    @State private var feed = "For You"
    @State private var category = "All"
    @State private var budget = 150.0
    @State private var query = ""
    @State private var stylistQuery = ""
    @State private var stylistKeywords = ""
    @State private var stylistColor = ""
    @State private var stylistReply = ""
    @State private var stylistLast = ""
    private let stylistPlanner = StylistPlanner()
    @State private var stylistBudget = "150"
    @State private var discoverySeed = ""
    @State private var discoveryBudget = ""
    @State private var photo: PhotosPickerItem?
    @State private var preview: UIImage?
    @State private var photoError = false
    @State private var filters = false
    @State private var retailerPresented = false
    @State private var showSamples = false
    @State private var offset = CGSize.zero
    @Namespace private var indicator
    private let feeds = ["For You","Trending","New","Deals"]
    @State private var tryOnSamplePhoto:Data?
    @State private var retailerFavorites:[String:GuestLook]=[:]
    private let destinations = ["Discover","Stylist","Mirror","Collection","You"]
    private let icons = ["rectangle.stack","sparkles","viewfinder","heart","person.crop.circle"]
    private var bg: Color { light ? Color(red:1,green:0.973,blue:0.98) : Color(red:0.098,green:0.082,blue:0.122) }
    private var panel: Color { light ? Color.white : Color(red:0.157,green:0.129,blue:0.184) }
    private var accent: Color { light ? Color(red:0.678,green:0.137,blue:0.365) : Color(red:1,green:0.604,blue:0.769) }
    private func refresh() { snapshot = session.snapshot(); revision += 1 }
    private func syncControls() { category = session.category; budget = Double(session.budgetCents)/100 }
    private func vote(_ v: Vote, id: String) {
        session.voteFor(id:id,vote:v)
        UIImpactFeedbackGenerator(style:.soft).impactOccurred()
        withAnimation(.spring(response:0.32,dampingFraction:0.8)) { offset = .zero; refresh() }
    }
    private func selectFeed(_ value:String) {
        withAnimation(.spring(response:0.32,dampingFraction:0.8)) { feed=value; offset = .zero }
    }
    var body: some View {
        let _ = revision
        VStack(spacing:10) {
            HStack {
                Text("sway.").font(.system(size:32,weight:.heavy)).foregroundStyle(accent)
                Spacer()
                Button { light.toggle() } label: { Image(systemName:light ? "moon" : "sun.max").frame(minWidth:44,minHeight:44) }.buttonStyle(.plain).accessibilityLabel(light ? "Dark theme" : "Light theme")
                Button { destination = "Collection" } label: { Label("\(retailerFavorites.count)",systemImage:"heart").frame(minHeight:44) }.buttonStyle(.plain).accessibilityLabel("Saved looks: \(retailerFavorites.count)")
            }.padding(.horizontal,16)
            // System tabs adopt the platform's native appearance (Liquid Glass on iOS 26+).
            TabView(selection:$destination) {
                ForEach(Array(destinations.enumerated()),id:\.offset) { i,name in
                    tabContent(name)
                        .padding(.horizontal,16)
                        .frame(maxWidth:.infinity,maxHeight:.infinity,alignment:.topLeading)
                        .background(bg)
                        .tabItem { Label(name,systemImage:icons[i]) }
                        .tag(name)
                }
            }
        }.padding(.top,8).background(bg.ignoresSafeArea()).tint(accent).preferredColorScheme(light ? .light : .dark)
        .onChange(of:accountToken){_,next in favoriteSync.reset(next)}
        .task { session.restore(value:snapshot); syncControls(); revision += 1 }
        .task {
            while !Task.isCancelled {
                await restoreSession()
                do { try await Task.sleep(nanoseconds:60_000_000_000) } catch { break }
            }
        }
        .task(id:photo) {
            preview=nil; photoError=false
            guard let photo else { return }
            do {
                let data = try await photo.loadTransferable(type:Data.self)
                guard !Task.isCancelled else { return }
                if let data, data.count <= 20_000_000, let image=UIImage(data:data) { preview=image } else { photoError=true }
            } catch { if !Task.isCancelled { photoError=true } }
        }
        #if DEBUG
        .fullScreenCover(isPresented:$retailerPresented) {
            RetailerDiscover(onClose:{retailerPresented=false})
                .padding(16).background(bg.ignoresSafeArea()).tint(accent)
                .preferredColorScheme(light ? .light : .dark)
        }
        #endif
        .sheet(isPresented:Binding(get:{!welcomeSeen},set:{if !$0{welcomeSeen=true}})){
            SwayWelcome(audience:$audience,initialCategory:category,initialBudget:budget,onSkip:{welcomeSeen=true},onFinish:{c,b in category=c;budget=b;session.updateCategory(value:c);session.updateBudget(cents:Int32(b*100));refresh();welcomeSeen=true})
                .presentationDetents([.large]).tint(accent)
        }
        .sheet(isPresented:$filters) {
            VStack(alignment:.leading,spacing:20) {
                heading("Your budget")
                Text("Up to $\(Int(budget))")
                Slider(value:$budget,in:25...250,step:5).onChange(of:budget) { _,value in session.updateBudget(cents:Int32(value*100)); refresh() }
                Button("Done") { filters=false }.buttonStyle(.borderedProminent)
            }.padding(24).presentationDetents([.medium]).preferredColorScheme(light ? .light : .dark)
        }
    }
    @MainActor private func restoreSession() async {
        guard !accountBusy,!swayAccessFresh(accountToken) else{return}
        accountBusy=true;accountMessage="";defer{accountBusy=false}
        do{
            guard let refresh=try SwayCredentialVault.read() else{accountToken=nil;return}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/refresh")!)
            request.httpMethod="POST";request.timeoutInterval=15;request.setValue("application/json",forHTTPHeaderField:"Content-Type")
            request.httpBody=try JSONSerialization.data(withJSONObject:["refresh_token":refresh])
            let (data,response)=try await session.data(for:request)
            if (response as? HTTPURLResponse)?.statusCode==401{try SwayCredentialVault.clear();accountToken=nil;return}
            guard (response as? HTTPURLResponse)?.statusCode==200,let object=try JSONSerialization.jsonObject(with:data) as? [String:Any],let next=object["refresh_token"] as? String,let access=object["access_token"] as? String else{throw URLError(.badServerResponse)}
            try SwayCredentialVault.save(next);try Task.checkCancellation();accountToken=access
        }catch{if !Task.isCancelled{accountMessage="Session could not be restored. Retrying automatically."}}
    }
    @ViewBuilder private func tabContent(_ name:String) -> some View {
        Group {
                switch name {
                case "Discover":
                    if showSamples { discovery } else { GuestDiscover(onSamples:{showSamples=true},initialQuery:discoverySeed,initialBudget:discoveryBudget,preferredAudience:audience,preferredCategory:category,preferredBudgetCents:Int(budget*100),saved:$retailerFavorites,accountAccess:accountToken,favoriteSync:favoriteSync,samplePhoto:$tryOnSamplePhoto) }
                case "Stylist": stylistContent
                
                case "Mirror":
                    ScrollView {
                        VStack(alignment:.leading,spacing:16) {
                            heading("Your fitting room")
                            Text("See a new look before you shop.").foregroundStyle(.secondary)
                            #if DEBUG
                            BetaTryOn(samplePhoto:$tryOnSamplePhoto).padding(16).background(panel,in:RoundedRectangle(cornerRadius:20))
                            #else
                            Text("AI generation is available only in the development build.")
                            #endif

                        }
                    }
                case "Collection":
                    GuestDiscover(onSamples:{destination="Discover";showSamples=true},preferredCategory:category,preferredBudgetCents:Int(budget*100),saved:$retailerFavorites,collectionOnly:true,accountAccess:accountToken,favoriteSync:favoriteSync,onExplore:{showSamples=false;destination="Discover"},samplePhoto:$tryOnSamplePhoto)
                case "Sample collection":
                    ScrollView {
                        VStack(alignment:.leading,spacing:14) {
                            heading("Your collection")
                            if session.savedCount() == 0 { Text("Save a look to start your collection.") }
                            ForEach(session.saved(),id:\.id) { p in
                                HStack {
                                    GarmentArt(id:p.id).frame(width:86,height:86).clipShape(RoundedRectangle(cornerRadius:14))
                                    VStack(alignment:.leading) {
                                        Text(p.title).font(.title3)
                                        Text("Sample · $\(Double(p.cents)/100,specifier:"%.2f")").font(.caption)
                                    }
                                    Spacer()
                                }
                            }
                        }.frame(maxWidth:.infinity,alignment:.leading)
                    }
                default: profile
                }
        }
    }
    private var stylistContent: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:12) {
                heading("Your personal stylist")
                Text("Describe an occasion, garment, color or price.")
                if !stylistLast.isEmpty {
                    Text("You: "+stylistLast)
                    Text(stylistReply)
                    Text("Search: "+stylistKeywords+" · "+stylistColor+" · USD "+stylistBudget+" per item").font(.caption)
                }
                ForEach(["Office outfit under $100","Weekend casual","Something cheaper","Try navy"],id:\.self){ suggestion in
                    Button(suggestion){stylistQuery=suggestion}.buttonStyle(.bordered)
                }
                TextField("Ask your stylist",text:$stylistQuery).textFieldStyle(.roundedBorder)
                Button("Send"){
                    let plan=stylistPlanner.interpret(message:String(stylistQuery.prefix(300)),previousKeywords:stylistKeywords,previousBudget:Int32(stylistBudget) ?? 150,previousColor:stylistColor)
                    stylistLast=String(stylistQuery.prefix(300));stylistQuery="";stylistKeywords=plan.keywords;stylistBudget=String(plan.budget);stylistColor=plan.color;stylistReply=plan.suggestion
                }.buttonStyle(.borderedProminent).disabled(stylistQuery.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                Button("Shop matching pieces"){
                    discoverySeed=[stylistColor,stylistKeywords].filter{!$0.isEmpty}.joined(separator:" ")
                    discoveryBudget=stylistBudget;showSamples=false;destination="Discover"
                }.buttonStyle(.bordered).disabled(stylistKeywords.isEmpty)
                Button("Start over"){stylistQuery="";stylistLast="";stylistKeywords="";stylistColor="";stylistReply="";stylistBudget="150"}
                Text("On-device guided stylist · Suggestions are not generated by an AI model.").font(.caption).foregroundStyle(.secondary)
            }
        }
    }
    private func heading(_ title:String) -> some View { Text(title).font(.system(size:32,design:.serif)) }
    private var searchField: some View {
        HStack {
            Image(systemName:"sparkles").foregroundStyle(accent)
            TextField("Find your next look",text:$query)
            Button { filters=true } label: { Image(systemName:"slider.horizontal.3").frame(minWidth:44,minHeight:44) }.buttonStyle(.plain).accessibilityLabel("Filters")
        }.padding(.horizontal,14).background(panel,in:Capsule())
    }
    private var discovery: some View {
        VStack(alignment:.leading,spacing:10) {
            Button("Back to live discovery"){showSamples=false}
            #if DEBUG
            Button { retailerPresented=true } label: { HStack { Text("Developer try-on tools"); Spacer(); Image(systemName:"arrow.right") }.padding(.vertical,6) }.buttonStyle(.bordered).buttonBorderShape(.capsule)
            #endif
            HStack(spacing:12) {
                ForEach(feeds,id:\.self) { name in
                    Button { selectFeed(name) } label: {
                        VStack(spacing:9) {
                            Text(name).font(.subheadline.weight(feed == name ? .semibold : .regular)).lineLimit(1)
                                .foregroundStyle(feed == name ? Color.primary : Color.secondary)
                            ZStack {
                                Capsule().fill(Color.clear).frame(height:3)
                                if feed == name { Capsule().fill(accent).frame(height:3).matchedGeometryEffect(id:"indicator",in:indicator) }
                            }
                        }.frame(maxWidth:.infinity,minHeight:44)
                    }.buttonStyle(.plain).accessibilityAddTraits(feed == name ? .isSelected : [])
                }
            }.contentShape(Rectangle()).simultaneousGesture(DragGesture(minimumDistance:35).onEnded { value in
                guard abs(value.translation.width)>abs(value.translation.height), let i=feeds.firstIndex(of:feed) else { return }
                selectFeed(feeds[min(feeds.count-1,max(0,i+(value.translation.width<0 ? 1 : -1)))])
            })
            searchField
            ScrollView(.horizontal,showsIndicators:false) {
                HStack(spacing:8) {
                    ForEach(["All","Jackets","Shirts","Pants"],id:\.self) { name in
                        Button { category=name;session.updateCategory(value:name);refresh() } label: {
                            Text(name).font(.subheadline).padding(.horizontal,15).padding(.vertical,8)
                                .frame(minHeight:44).background(category == name ? accent : panel,in:Capsule())
                                .foregroundStyle(category == name ? (light ? Color.white : Color.black) : Color.primary)
                        }.buttonStyle(.plain).accessibilityAddTraits(category == name ? .isSelected : [])
                    }
                }
            }
            Text(feed == "For You" ? "Sample collection" : "Sample sort · not live").font(.caption).foregroundStyle(.secondary)
            if let p=session.currentFor(feed:feed,query:query) {
                GeometryReader { geo in
                    GarmentArt(id:p.id).frame(width:geo.size.width,height:geo.size.height)
                        .overlay(alignment:.bottomLeading) {
                            VStack(alignment:.leading,spacing:6) {
                                Text("Illustration").font(.caption)
                                Text(p.title).font(.system(size:29,design:.serif))
                                Text("$\(Double(p.cents)/100,specifier:"%.2f") · sample price").font(.subheadline)
                            }.foregroundStyle(.white).padding(18).frame(maxWidth:.infinity,alignment:.leading)
                                .background(LinearGradient(colors:[.clear,.black.opacity(0.86)],startPoint:.top,endPoint:.bottom))
                        }
                        .overlay(alignment:.top) {
                            if abs(offset.width)>45 || offset.height < -45 {
                                Text(offset.height < -45 && abs(offset.height)>abs(offset.width) ? "LOVE" : offset.width>0 ? "SAVE" : "PASS")
                                    .font(.largeTitle.bold()).padding(12).background(.black.opacity(0.8),in:RoundedRectangle(cornerRadius:12)).foregroundStyle(.white).padding(20)
                            }
                        }.clipShape(RoundedRectangle(cornerRadius:28)).offset(offset).rotationEffect(.degrees(Double(offset.width/35)))
                        .gesture(DragGesture().onChanged { offset=$0.translation }.onEnded { v in
                            if v.translation.height < -100 && abs(v.translation.height)>abs(v.translation.width) { vote(.love,id:p.id) }
                            else if v.translation.width>100 { vote(.like,id:p.id) }
                            else if v.translation.width < -100 { vote(.pass,id:p.id) }
                            else { withAnimation(.spring()) { offset = .zero } }
                        })
                }.id(p.id)
                HStack(spacing:6) {
                    Button { session.undo();refresh() } label: { Image(systemName:"arrow.uturn.backward") }.accessibilityLabel("Undo")
                    Spacer(minLength:0)
                    Button("Pass") { vote(.pass,id:p.id) }
                    Button("Try on") { destination="Mirror" }.buttonStyle(.borderedProminent)
                    Button("Save") { vote(.like,id:p.id) }
                    Spacer(minLength:0)
                    Button { vote(.love,id:p.id) } label: { Image(systemName:"star") }.accessibilityLabel("Love")
                }.buttonStyle(.bordered)
            } else {
                Spacer()
                heading("You're all caught up")
                Text("Try another category or undo a choice.").foregroundStyle(.secondary)
                Button("Clear category and search") { category="All";session.updateCategory(value:category);query="";selectFeed("For You");refresh() }.buttonStyle(.borderedProminent)
                Button("Undo last choice") { session.undo();refresh() }
                Spacer()
            }
            Text("Swipe card to rate · swipe or tap top tabs").font(.caption2).foregroundStyle(.secondary)
        }
    }
    private var profile: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:16) {
                heading("Make it yours")
                SwayEmailAccount(busy:$accountBusy,token:$accountToken,message:$accountMessage,audience:$audience)
                Text("No account required. Shopping preferences stay on this device unless you choose to sync.").font(.subheadline).foregroundStyle(.secondary)
                Picker("Shopping preference",selection:$audience){ForEach(["All","Men","Women"],id:\.self){Text($0).tag($0)}}.pickerStyle(.segmented)
                Text("01 / Full-body photo").font(.headline)
                Text("Stand in even light with your whole body visible. Your photo stays in this session.")
                if let preview { Image(uiImage:preview).resizable().scaledToFit().frame(maxHeight:250) }
                if photoError { Text("Unable to load photo. Try another.") }
                PhotosPicker(selection:$photo,matching:.images) { Label("Choose body photo",systemImage:"photo") }.buttonStyle(.borderedProminent)
                Button("Remove photo") { photo=nil;preview=nil;tryOnSamplePhoto=nil }
                Text("02 / Shopping preferences").font(.headline)
                Text("Budget $\(Int(budget))")
                Button("Edit filters") { filters=true }
                Button("Reset preferences and photo",role:.destructive) { session.reset();syncControls();query="";photo=nil;preview=nil;tryOnSamplePhoto=nil;refresh() }
                Text("Body measurements and appearance analysis are not connected yet.").font(.caption)
            }.frame(maxWidth:.infinity,alignment:.leading)
        }
    }
}

private struct GarmentArt: View {
    let id:String
    private var garment:Color {
        switch id {
        case "olive": return Color(red:0.40,green:0.44,blue:0.30)
        case "navy": return Color(red:0.16,green:0.23,blue:0.31)
        case "linen": return Color(red:0.90,green:0.86,blue:0.75)
        case "sand": return Color(red:0.74,green:0.64,blue:0.49)
        default: return Color(red:0.25,green:0.36,blue:0.28)
        }
    }
    var body: some View {
        Canvas { context,size in
            let s=min(size.width,size.height)*0.83
            let ox=(size.width-s)/2, oy=(size.height-s)/2
            let coords:[(CGFloat,CGFloat)] = id == "sand" ? [(0.27,0.12),(0.73,0.12),(0.76,0.91),(0.54,0.91),(0.50,0.42),(0.46,0.91),(0.24,0.91)] : [(0.36,0.13),(0.18,0.21),(0.04,0.61),(0.20,0.67),(0.27,0.43),(0.27,0.88),(0.73,0.88),(0.73,0.43),(0.80,0.67),(0.96,0.61),(0.82,0.21),(0.64,0.13),(0.50,0.24)]
            var path=Path()
            for (index,p) in coords.enumerated() {
                let pt=CGPoint(x:ox+p.0*s,y:oy+p.1*s)
                if index == 0 { path.move(to:pt) } else { path.addLine(to:pt) }
            }
            path.closeSubpath()
            context.fill(path,with:.color(garment))
            context.stroke(path,with:.color(.black.opacity(0.25)),lineWidth:s*0.009)
            if id != "sand" {
                var seam=Path();seam.move(to:CGPoint(x:ox+s*0.5,y:oy+s*0.24));seam.addLine(to:CGPoint(x:ox+s*0.5,y:oy+s*0.88))
                context.stroke(seam,with:.color(.black.opacity(0.28)),lineWidth:s*0.009)
            }
        }.background(LinearGradient(colors:[Color(red:0.89,green:0.87,blue:0.82),Color(red:0.61,green:0.61,blue:0.55)],startPoint:.top,endPoint:.bottom)).accessibilityLabel("Illustrated garment")
    }
}



private struct SwayWelcome:View {
    @Binding var audience:String
    @State private var step=0
    @State private var chosen:String
    @State private var budget:Double
    @State private var practiced=""
    @GestureState private var practiceDrag:CGFloat=0
    @State private var practiceWidth:CGFloat=0
    let onSkip:()->Void
    let onFinish:(String,Double)->Void
    init(audience:Binding<String>,initialCategory:String,initialBudget:Double,onSkip:@escaping ()->Void,onFinish:@escaping (String,Double)->Void){
        _audience=audience;_chosen=State(initialValue:initialCategory);_budget=State(initialValue:min(250,max(25,initialBudget)));self.onSkip=onSkip;self.onFinish=onFinish
    }
    var body:some View{
        ScrollView{
            VStack(alignment:.leading,spacing:20){
                HStack{if step>0{Button("Back"){step-=1}};Spacer();Button("Skip",action:onSkip)}
                Text("sway.").font(.system(size:38,weight:.heavy)).foregroundStyle(.tint)
                ProgressView(value:Double(step+1),total:3)
                Text(["Find your kind of style","Make it yours","Swipe. Style. Repeat."][step]).font(.system(size:36,design:.serif))
                if step==0{
                    Label("Discover clothing you love.",systemImage:"sparkles")
                    Label("Save favorites and build outfits.",systemImage:"heart")
                    Text("No account or body photo needed to browse.").foregroundStyle(.secondary)
                }else if step==1{
                    Picker("Shop for",selection:$audience){ForEach(["All","Men","Women"],id:\.self){Text($0).tag($0)}}.pickerStyle(.segmented)
                    Text("What would you like to explore?")
                    ForEach(["All","Jackets","Shirts","Pants"],id:\.self){c in Button{chosen=c}label:{HStack{Text(c);Spacer();if chosen==c{Image(systemName:"checkmark.circle.fill")}}}.buttonStyle(.bordered)}
                    Text("Preferred budget: $"+String(Int(budget)))
                    Slider(value:$budget,in:25...250,step:5)
                    Text("You can change these anytime.").foregroundStyle(.secondary)
                }else{
                    VStack(spacing:12){Image(systemName:"tshirt").font(.system(size:72));Text("Sample garment");Text(practiceDrag>20 ? "♡ SAVE" : practiceDrag < -20 ? "× PASS" : practiced.isEmpty ? "Swipe this card":practiced).font(.headline);Text("Practice only · no changes to your collection").font(.caption).foregroundStyle(.secondary)}.frame(maxWidth:.infinity).padding(24).background(.thinMaterial,in:RoundedRectangle(cornerRadius:20))
                    .background(GeometryReader{proxy in Color.clear.onAppear{practiceWidth=proxy.size.width}.onChange(of:proxy.size.width){_,width in practiceWidth=width}})
                    .rotationEffect(.degrees(Double(practiceDrag)/30))
                    .offset(x:practiceDrag*0.25)
                    .gesture(DragGesture(minimumDistance:20).updating($practiceDrag){v,state,_ in if abs(v.translation.width)>abs(v.translation.height){state=v.translation.width}}.onEnded{v in if abs(v.translation.width)>abs(v.translation.height) && practiceWidth>0 && abs(v.translation.width)>=practiceWidth*0.65{practiced=v.translation.width>0 ? "Saved":"Passed";UIImpactFeedbackGenerator(style:.soft).impactOccurred()}})
                    HStack{Button("× Pass"){practiced="Passed"}.buttonStyle(.bordered);Spacer();Button("♡ Save"){practiced="Saved"}.buttonStyle(.borderedProminent)}
                    Text("Swipe left to pass, right to save. Try-on is optional.").foregroundStyle(.secondary)
                }
                Button(step==2 ? "Explore my style":"Continue"){if step<2{step+=1}else{onFinish(chosen,budget)}}.buttonStyle(.borderedProminent).frame(maxWidth:.infinity)
            }.padding(28)
        }
    }
}

private final class SwayAccountNoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
private struct SwayEmailAccount: View {
    @State private var email=""
    @State private var code=""
    @State private var sent=false
    @Binding var busy:Bool
    @Binding var token:String?
    @Binding var message:String
    @Binding var audience:String
    @State private var cloudRevision:Int?
    @State private var cloudAudience:String?
    @State private var job:Task<Void,Never>?
    @State private var appleNonce:String?
    @State private var confirmDeletion=false
    @State private var appleDeletionRequired=false
    var body: some View {
        VStack(alignment:.leading,spacing:10){
            Text(token == nil ? "Account · Guest":"Account · Signed in").font(.headline)
            if token != nil {
                Text("Optional cloud shopping preference").font(.caption)
                Text("Cloud: "+(cloudAudience ?? (cloudRevision == 0 ? "Not set":"Not loaded"))+" · Device: "+audience).font(.caption)
                Button("Check cloud preference"){syncPreferences(upload:false)}.disabled(busy)
                Button("Use cloud preference"){if let value=cloudAudience{audience=value}}.disabled(busy || cloudAudience == nil)
                Button("Save device preference to cloud"){syncPreferences(upload:true)}.disabled(busy || cloudRevision == nil)
                if Bundle.main.object(forInfoDictionaryKey:"SwayAccountDeletionEnabled") as? String == "YES" {
                    Button("Delete account",role:.destructive){appleDeletionRequired=false;confirmDeletion=true}.disabled(busy)
                    if appleDeletionRequired && Bundle.main.object(forInfoDictionaryKey:"SwayAppleSignInEnabled") as? String == "YES" {
                        Text("Authorize Apple to permanently delete this account.").font(.caption)
                        SignInWithAppleButton(.continue,onRequest:{_ in busy=true},onCompletion:{result in
                            busy=false
                            guard appleDeletionRequired,case .success(let authorization)=result,let credential=authorization.credential as? ASAuthorizationAppleIDCredential,let data=credential.authorizationCode,let code=String(data:data,encoding:.utf8),!code.isEmpty else{message="Apple authorization was not completed.";return}
                            appleDeletionRequired=false;deleteAccount(appleCode:code)
                        }).signInWithAppleButtonStyle(.black).frame(height:44).disabled(busy)
                    }
                }
                Button("Sign out"){signOut()}.disabled(busy)
                Button("Clear this device only"){do{try SwayCredentialVault.clear();token=nil;sent=false;email="";code="";message=""}catch{message="Unable to clear session."}}.disabled(busy)
                if !message.isEmpty {Text(message).font(.caption)}
            } else {
                if Bundle.main.object(forInfoDictionaryKey:"SwayAppleSignInEnabled") as? String == "YES" && !sent {
                    SignInWithAppleButton(.continue,onRequest:{ request in
                        var bytes=[UInt8](repeating:0,count:32)
                        guard SecRandomCopyBytes(kSecRandomDefault,bytes.count,&bytes)==errSecSuccess else{appleNonce=nil;message="Unable to start sign-in.";return}
                        let nonce=Data(bytes).base64EncodedString().replacingOccurrences(of:"+",with:"-").replacingOccurrences(of:"/",with:"_").replacingOccurrences(of:"=",with:"")
                        appleNonce=nonce;busy=true;message=""
                        request.nonce=SHA256.hash(data:Data(nonce.utf8)).map{String(format:"%02x",$0)}.joined()
                    },onCompletion:{ result in completeApple(result) })
                    .signInWithAppleButtonStyle(.black).frame(height:44).disabled(busy)
                }
                if googleConfigured && !sent { Button("Continue with Google"){googleSignIn()}.buttonStyle(.bordered).disabled(busy) }
                TextField("Email address",text:$email).textContentType(.emailAddress).keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled().textFieldStyle(.roundedBorder).disabled(sent || busy)
                if sent { TextField("Verification code",text:$code).textContentType(.oneTimeCode).keyboardType(.numberPad).textFieldStyle(.roundedBorder).disabled(busy) }
                Button(busy ? "Please wait…":(sent ? "Verify code":"Continue with email")){submit()}.buttonStyle(.borderedProminent).disabled(busy || !email.contains("@") || (sent && code.range(of:"^[0-9]{6}$",options:.regularExpression)==nil))
                if sent { Button("Change email or request new code"){sent=false;code="";message=""}.disabled(busy) }
                if !message.isEmpty {Text(message).font(.caption)}
            }
        }.onChange(of:token){_,_ in cloudRevision=nil;cloudAudience=nil}.onDisappear{code="";sent=false;confirmDeletion=false;appleDeletionRequired=false;cloudRevision=nil;cloudAudience=nil}
        .alert("Permanently delete account?",isPresented:$confirmDeletion){
            Button("Cancel",role:.cancel){}
            Button("Delete permanently",role:.destructive){deleteAccount()}
        } message:{Text("Your account will be deleted. Local shopping preferences remain on this device. This cannot be undone.")}
    }
    private func syncPreferences(upload:Bool){
        guard !busy,let access=token,!upload || cloudRevision != nil else{return}
        let revision=cloudRevision,local=audience
        busy=true;message=""
        job=Task { @MainActor in
            defer{busy=false}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/preferences")!)
                request.timeoutInterval=15
                request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")
                if upload,let revision=revision{
                    request.httpMethod="PUT"
                    request.setValue("application/json",forHTTPHeaderField:"Content-Type")
                    request.httpBody=try JSONSerialization.data(withJSONObject:["audience":local,"revision":revision])
                }
                let (data,response)=try await session.data(for:request)
                guard token==access else{return}
                guard let status=(response as? HTTPURLResponse)?.statusCode,[200,409].contains(status),
                      let row=try JSONSerialization.jsonObject(with:data) as? [String:Any],
                      let next=row["revision"] as? Int,next>=0 else{throw URLError(.badServerResponse)}
                let remote=row["audience"] as? String
                guard remote.map({["All","Men","Women"].contains($0)}) ?? (next==0) else{throw URLError(.badServerResponse)}
                cloudRevision=next;cloudAudience=remote
                message=status==409 ? "Cloud preferences changed. Review both choices before saving again." : (upload ? "Cloud preference saved.":"Cloud preference loaded.")
            }catch{cloudRevision=nil;cloudAudience=nil;message="Cloud sync unavailable. Local preferences are unchanged."}
        }
    }
    private func completeApple(_ result:Result<ASAuthorization,Error>){
        guard let nonce=appleNonce else{return}
        appleNonce=nil
        guard case .success(let authorization)=result,
              let credential=authorization.credential as? ASAuthorizationAppleIDCredential,
              let data=credential.identityToken,let idToken=String(data:data,encoding:.utf8) else{
            busy=false
            if case .failure(let error)=result,(error as? ASAuthorizationError)?.code == .canceled{return}
            message="Apple sign-in could not be completed.";return
        }
        job=Task { @MainActor in
            defer{busy=false}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/apple")!)
                request.httpMethod="POST";request.timeoutInterval=15
                request.setValue("application/json",forHTTPHeaderField:"Content-Type")
                request.httpBody=try JSONSerialization.data(withJSONObject:["id_token":idToken,"nonce":nonce])
                let (data,response)=try await session.data(for:request)
                try Task.checkCancellation()
                guard (response as? HTTPURLResponse)?.statusCode==200,
                      let object=try JSONSerialization.jsonObject(with:data) as? [String:Any],
                      let access=object["access_token"] as? String,!access.isEmpty,
                      let refresh=object["refresh_token"] as? String else{throw URLError(.badServerResponse)}
                try SwayCredentialVault.save(refresh)
                token=access;sent=false;email="";code=""
            }catch{if !Task.isCancelled{message="Apple sign-in could not be completed. Try again or continue with email."}}
        }
    }
    private var googleConfigured:Bool {
        guard let client=Bundle.main.object(forInfoDictionaryKey:"GIDClientID") as? String,
              let server=Bundle.main.object(forInfoDictionaryKey:"GIDServerClientID") as? String,
              let types=Bundle.main.object(forInfoDictionaryKey:"CFBundleURLTypes") as? [[String:Any]] else{return false}
        let reversed=client.split(separator:".").reversed().joined(separator:".")
        return client.hasSuffix(".apps.googleusercontent.com") && server.hasSuffix(".apps.googleusercontent.com") && types.contains{($0["CFBundleURLSchemes"] as? [String])?.contains(reversed)==true}
    }
    private func googleSignIn(){
        guard !busy,googleConfigured,
              let scene=UIApplication.shared.connectedScenes.compactMap({$0 as? UIWindowScene}).first(where:{$0.activationState == .foregroundActive}),
              let root=scene.windows.first(where:{$0.isKeyWindow})?.rootViewController else{return}
        var presenter=root
        while let next=presenter.presentedViewController{presenter=next}
        var bytes=[UInt8](repeating:0,count:32)
        guard SecRandomCopyBytes(kSecRandomDefault,bytes.count,&bytes)==errSecSuccess else{message="Unable to start sign-in.";return}
        let nonce=Data(bytes).base64EncodedString().replacingOccurrences(of:"+",with:"-").replacingOccurrences(of:"/",with:"_").replacingOccurrences(of:"=",with:"")
        let hashed=SHA256.hash(data:Data(nonce.utf8)).map{String(format:"%02x",$0)}.joined()
        busy=true;message=""
        job=Task { @MainActor in
            defer{busy=false}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                let result=try await GIDSignIn.sharedInstance.signIn(withPresenting:presenter,hint:nil,additionalScopes:nil,nonce:hashed)
                guard let idToken=result.user.idToken?.tokenString else{throw URLError(.userAuthenticationRequired)}
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/google")!)
                request.httpMethod="POST";request.timeoutInterval=15
                request.setValue("application/json",forHTTPHeaderField:"Content-Type")
                request.httpBody=try JSONSerialization.data(withJSONObject:["id_token":idToken,"nonce":nonce])
                let (data,response)=try await session.data(for:request)
                try Task.checkCancellation()
                guard (response as? HTTPURLResponse)?.statusCode==200,
                      let object=try JSONSerialization.jsonObject(with:data) as? [String:Any],
                      let access=object["access_token"] as? String,!access.isEmpty,
                      let refresh=object["refresh_token"] as? String else{throw URLError(.badServerResponse)}
                try SwayCredentialVault.save(refresh)
                token=access;sent=false;email="";code=""
            }catch{if !Task.isCancelled{message="Google sign-in could not be completed. Continue with email or try again."}}
            GIDSignIn.sharedInstance.signOut()
        }
    }
    private func deleteAccount(appleCode:String?=nil){
        guard !busy,let access=token else{return}
        busy=true;message=""
        job=Task { @MainActor in
            defer{busy=false}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/delete")!)
                request.httpMethod="POST";request.timeoutInterval=15
                request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")
                request.setValue("application/json",forHTTPHeaderField:"Content-Type")
                var body=["confirm":"DELETE"];if let appleCode=appleCode{body["apple_code"]=appleCode}
                request.httpBody=try JSONSerialization.data(withJSONObject:body)
                let (data,response)=try await session.data(for:request)
                let status=(response as? HTTPURLResponse)?.statusCode
                if status==403,let object=try? JSONSerialization.jsonObject(with:data) as? [String:Any],object["code"] as? String=="apple_authorization_required"{appleDeletionRequired=true;message="Apple authorization is required to complete deletion.";return}
                if status==403{message="Sign out, sign in again to the same account, then retry deletion within five minutes.";return}
                if status==409{message="This account requires assisted deletion. Please contact support.";return}
                if status==429{message="Please wait before retrying deletion.";return}
                guard status==200,
                      let object=try JSONSerialization.jsonObject(with:data) as? [String:Any],
                      object["status"] as? String=="deleted" else{throw URLError(.badServerResponse)}
                token=nil;sent=false;email="";code=""
                try SwayCredentialVault.clear()
                message="Account deleted."
            }catch{message="Deletion or local cleanup could not be confirmed. Please contact support."}
        }
    }
    private func signOut(){
        guard !busy,let access=token else{return}
        busy=true;message=""
        job=Task { @MainActor in
            defer{if !Task.isCancelled{busy=false}}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/logout")!)
                request.httpMethod="POST";request.timeoutInterval=15
                request.setValue("Bearer "+access,forHTTPHeaderField:"Authorization")
                let (_,response)=try await session.data(for:request)
                guard (response as? HTTPURLResponse)?.statusCode==200 else{throw URLError(.badServerResponse)}
                try SwayCredentialVault.clear()
                token=nil;sent=false;email="";code=""
            }catch{if !Task.isCancelled{message="Sign-out could not be confirmed. Try again or clear this device."}}
        }
    }
    private func submit(){
        guard !busy else{return}
        busy=true;message=""
        let verify=sent
        var payload=["email":email.trimmingCharacters(in:.whitespacesAndNewlines)]
        if verify{payload["code"]=code}
        job=Task { @MainActor in
            defer{if !Task.isCancelled{busy=false}}
            let session=URLSession(configuration:.ephemeral,delegate:SwayAccountNoRedirect(),delegateQueue:nil)
            defer{session.finishTasksAndInvalidate()}
            do{
                let endpoint=verify ? "verify":"start"
                var request=URLRequest(url:URL(string:"https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/account/email/"+endpoint)!)
                request.httpMethod="POST";request.timeoutInterval=15;request.setValue("application/json",forHTTPHeaderField:"Content-Type")
                request.httpBody=try JSONSerialization.data(withJSONObject:payload)
                let (data,response)=try await session.data(for:request)
                try Task.checkCancellation()
                guard (response as? HTTPURLResponse)?.statusCode==200 else{throw URLError(.badServerResponse)}
                if verify{
                    guard let object=try JSONSerialization.jsonObject(with:data) as? [String:Any],let value=object["access_token"] as? String,!value.isEmpty else{throw URLError(.cannotParseResponse)}
                    guard let refresh=object["refresh_token"] as? String else{throw URLError(.cannotParseResponse)}
                    try SwayCredentialVault.save(refresh);token=value;code=""
                }else{sent=true}
            }catch{if !Task.isCancelled{message="Unable to complete sign-in. Please try again later."}}
        }
    }
}

 // Device-only Keychain storage; never synchronize refresh credentials to iCloud.
private enum SwayCredentialVault {
    private static var query:[String:Any] {
        [kSecClass as String:kSecClassGenericPassword,
         kSecAttrService as String:"sway.account.refresh.v1",
         kSecAttrAccount as String:"refresh"]
    }
    static func save(_ token:String) throws {
        guard !token.isEmpty,token.utf8.count<=1024 else{throw URLError(.cannotDecodeContentData)}
        let data=Data(token.utf8)
        let status=SecItemUpdate(query as CFDictionary,[kSecValueData as String:data] as CFDictionary)
        if status==errSecSuccess{return}
        guard status==errSecItemNotFound else{throw NSError(domain:NSOSStatusErrorDomain,code:Int(status))}
        var item=query
        item[kSecValueData as String]=data
        item[kSecAttrAccessible as String]=kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let added=SecItemAdd(item as CFDictionary,nil)
        guard added==errSecSuccess else{throw NSError(domain:NSOSStatusErrorDomain,code:Int(added))}
    }
    static func read() throws -> String? {
        var item=query
        item[kSecReturnData as String]=true
        item[kSecMatchLimit as String]=kSecMatchLimitOne
        var result:CFTypeRef?
        let status=SecItemCopyMatching(item as CFDictionary,&result)
        if status==errSecItemNotFound{return nil}
        guard status==errSecSuccess,let data=result as? Data,let token=String(data:data,encoding:.utf8) else{throw NSError(domain:NSOSStatusErrorDomain,code:Int(status))}
        return token
    }
    static func clear() throws {
        let status=SecItemDelete(query as CFDictionary)
        guard status==errSecSuccess || status==errSecItemNotFound else{throw NSError(domain:NSOSStatusErrorDomain,code:Int(status))}
    }
}

 // Unverified JWT expiry is only a refresh hint; never used to authorize requests.
private func swayAccessFresh(_ token:String?) -> Bool {
    guard let token else{return false}
    let parts=token.split(separator:".")
    guard parts.count==3 else{return false}
    var payload=String(parts[1]).replacingOccurrences(of:"-",with:"+").replacingOccurrences(of:"_",with:"/")
    payload += String(repeating:"=",count:(4-payload.count%4)%4)
    guard let data=Data(base64Encoded:payload),let object=(try? JSONSerialization.jsonObject(with:data)) as? [String:Any],let expiry=object["exp"] as? Double else{return false}
    return expiry>Date().timeIntervalSince1970+60
}
