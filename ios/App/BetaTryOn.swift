#if DEBUG
import SwiftUI
import PhotosUI
import UIKit
import ImageIO
import Security

private struct BetaFailure: LocalizedError {
    let errorDescription: String?
    init(_ message: String) { errorDescription = message }
}

private final class NoBetaRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private actor BetaAPI {
    static let shared = BetaAPI()
    private let base = URL(string: "https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/v1/")!
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil; config.httpCookieStorage = nil
        config.timeoutIntervalForRequest = 195; config.timeoutIntervalForResource = 210
        return URLSession(configuration: config, delegate: NoBetaRedirects(), delegateQueue: nil)
    }()
    private var enrolled: String?
    private func token() throws -> String {
        let query: [String: Any] = [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"sway.beta.session.v1", kSecAttrAccount as String:"installation"]
        var lookup = query
        lookup[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        if status == errSecSuccess {
            guard let data = item as? Data, let value = String(data:data,encoding:.utf8), value.range(of:"^[a-f0-9]{64}$",options:.regularExpression) != nil else { throw BetaFailure("SWAY session unavailable.") }
            return value
        }
        guard status == errSecItemNotFound else { throw BetaFailure("SWAY session unavailable.") }
        var bytes = [UInt8](repeating:0,count:32)
        let randomStatus = bytes.withUnsafeMutableBytes { buffer in SecRandomCopyBytes(kSecRandomDefault,buffer.count,buffer.baseAddress!) }
        guard randomStatus == errSecSuccess else { throw BetaFailure("SWAY session unavailable.") }
        let value = bytes.map { String(format:"%02x",$0) }.joined()
        var entry = query
        entry[kSecValueData as String] = Data(value.utf8)
        entry[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(entry as CFDictionary,nil) == errSecSuccess else { throw BetaFailure("Could not save your SWAY session.") }
        return value
    }
    private func request(_ path:String,token:String) -> URLRequest {
        var r = URLRequest(url:URL(string:path,relativeTo:base)!.absoluteURL)
        r.httpMethod = "POST"; r.setValue("Bearer "+token,forHTTPHeaderField:"Authorization")
        return r
    }
    private func check(_ response: URLResponse) throws {
        switch (response as? HTTPURLResponse)?.statusCode {
        case 200: return
        case 401: throw BetaFailure("Your SWAY beta session is not authorized.")
        case 403: throw BetaFailure("This retailer garment is no longer approved for try-on.")
        case 429: throw BetaFailure("Beta allowance reached or busy. Try again later.")
        case 503: throw BetaFailure("Try-on beta is not open yet.")
        default: throw BetaFailure("Could not create a preview. Try again later.")
        }
    }
    func render(person:Data,garment:Data?,category:String,photoType:String,catalogId:String?=nil) async throws -> Data {
        if let catalogId {
            guard catalogId.range(of:"^[A-Za-z0-9_-]{1,80}$",options:.regularExpression) != nil else { throw BetaFailure("Invalid retailer garment.") }
        } else if garment == nil { throw BetaFailure("Choose a garment.") }
        let value = try token()
        if enrolled != value {
            var r = request("beta/session",token:value); r.timeoutInterval = 15
            let (_, response) = try await session.data(for:r)
            try check(response); enrolled = value
        }
        try Task.checkCancellation()
        let boundary = "sway-"+UUID().uuidString
        var body = Data()
        func append(_ text:String) { body.append(contentsOf:text.utf8) }
        let fields = catalogId.map { [("sample_consent","true"),("catalog_item",$0)] } ?? [("sample_consent","true"),("category",category),("photo_type",photoType)]
        for (name,value) in fields {
            append("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n")
        }
        var images = [("person",person)]
        if catalogId == nil, let garment { images.append(("garment",garment)) }
        for (name,data) in images {
            append("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"; filename=\"\(name).jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
            body.append(data); append("\r\n")
        }
        append("--\(boundary)--\r\n")
        var r = request(catalogId == nil ? "try-on" : "beta/catalog-try-on",token:value)
        r.setValue("multipart/form-data; boundary="+boundary,forHTTPHeaderField:"Content-Type")
        r.httpBody = body
        let (stream,response) = try await session.bytes(for:r)
        try check(response)
        guard ["image/jpeg","image/png","image/webp"].contains(response.mimeType ?? "") else { throw BetaFailure("Unexpected preview format.") }
        var output = Data()
        for try await byte in stream {
            guard output.count < 8_000_000 else { throw BetaFailure("Preview too large.") }
            output.append(byte)
        }
        return output
    }
}

private func betaJPEG(_ data:Data) throws -> Data {
    guard data.count <= 20_000_000,
          let source = CGImageSourceCreateWithData(data as CFData,nil),
          let thumbnail = CGImageSourceCreateThumbnailAtIndex(source,0,[kCGImageSourceCreateThumbnailFromImageAlways:true,kCGImageSourceCreateThumbnailWithTransform:true,kCGImageSourceThumbnailMaxPixelSize:1200,kCGImageSourceShouldCacheImmediately:true] as CFDictionary)
    else { throw BetaFailure("Choose a smaller sample image.") }
    let image = UIImage(cgImage:thumbnail)
    for quality in [0.88,0.75,0.60] {
        if let jpeg = image.jpegData(compressionQuality:quality), jpeg.count <= 2_000_000 { return jpeg }
    }
    throw BetaFailure("Choose a smaller sample image.")
}

struct BetaTryOn: View {
    var catalogId:String? = nil
    var catalogTitle:String? = nil
    init(catalogId:String?=nil,catalogTitle:String?=nil,samplePhoto:Binding<Data?> = .constant(nil)){self.catalogId=catalogId;self.catalogTitle=catalogTitle;self._samplePhoto=samplePhoto}
    @State private var personPick: PhotosPickerItem?
    @State private var garmentPick: PhotosPickerItem?
    @Binding var samplePhoto:Data?
    @State private var person: Data?
    @State private var garment: Data?
    @State private var result: UIImage?
    @State private var comparison = "After"
    @State private var expanded = false
    @State private var category = "tops"
    @State private var photoType = "flat-lay"
    @State private var consent = false
    @State private var busy = false
    @State private var message: String?
    @State private var job: Task<Void,Never>?
    var body: some View {
        VStack(alignment:.leading,spacing:12) {
            Text("Sample preview · Beta").font(.caption.weight(.semibold)).foregroundStyle(Color.accentColor)
            Text("Use licensed or synthetic non-sensitive sample images only.").font(.caption).foregroundStyle(.secondary)
            if let catalogTitle { Text(catalogTitle).font(.headline); Text("The approved retailer garment is resolved securely by SWAY.").font(.caption) }
            HStack {
                PhotosPicker(selection:$personPick,matching:.images) { photoLabel("Person photo",data:person) }
                if catalogId == nil { PhotosPicker(selection:$garmentPick,matching:.images) { photoLabel("Garment photo",data:garment) } }
            }.disabled(busy)
            if catalogId == nil {
            Picker("Garment category",selection:$category) {
                Text("Top").tag("tops"); Text("Pants").tag("bottoms"); Text("Dress").tag("one-pieces")
            }.pickerStyle(.segmented).disabled(busy)
            Picker("Garment photo",selection:$photoType) {
                Text("Product photo").tag("flat-lay"); Text("On a model").tag("model")
            }.pickerStyle(.segmented).disabled(busy)
            }
            Toggle("I have permission to use these non-sensitive sample images and send them to the cloud AI provider.",isOn:$consent).font(.footnote).disabled(busy)
            Button { generate() } label: { Label("Try it on",systemImage:"sparkles").font(.headline).frame(maxWidth:.infinity,minHeight:40) }.buttonStyle(.borderedProminent)
                .disabled(busy || person == nil || (catalogId == nil && garment == nil) || !consent || result != nil)
            if busy { ProgressView("Creating your look…"); Button("Cancel and clear images",role:.destructive){clearImages();message="Preview canceled. Server processing may continue."} }
            if let message { Text(message).font(.footnote).foregroundStyle(.secondary).accessibilityLabel(message) }
            if let result {
                Text("Your new look").font(.system(size:28,design:.serif))
                Picker("Preview",selection:$comparison){Text("Before").tag("Before");Text("After").tag("After");Text("Compare").tag("Compare")}.pickerStyle(.segmented)
                if comparison=="Compare",let person,let original=UIImage(data:person){
                    HStack(alignment:.top,spacing:8){
                        VStack{Image(uiImage:original).resizable().scaledToFit().accessibilityLabel("Before");Text("Before").font(.caption)}
                        VStack{Image(uiImage:result).resizable().scaledToFit().accessibilityLabel("After");Text("After").font(.caption)}
                    }
                }else{
                    Image(uiImage:comparison=="Before" ? (person.flatMap{UIImage(data:$0)} ?? result):result).resizable().scaledToFit().frame(maxHeight:expanded ? 650:380).clipShape(RoundedRectangle(cornerRadius:20)).accessibilityLabel(comparison)
                    Button(expanded ? "Reduce preview":"Enlarge preview"){expanded.toggle()}
                }
                Text("Appearance preview, not measured fit.").font(.caption)
                Button("Try another preview"){reset();comparison="After";expanded=false}
            }
            Text("The cloud provider may retain uploads. Your sample photo stays in this app session until removed. Leaving may not cancel server work.").font(.caption)
            Button("Clear images and result") {
                clearImages()
            }.disabled(busy)
        }
        .task(id:personPick) { person=samplePhoto; reset(); if let pick = personPick { person=nil;samplePhoto=nil; do { let d = try await load(pick); try Task.checkCancellation(); person=d;samplePhoto=d } catch is CancellationError {} catch { if !Task.isCancelled { message="Could not load sample image." } } } }
        .task(id:garmentPick) { garment=nil; reset(); if let pick = garmentPick { do { let d = try await load(pick); try Task.checkCancellation(); garment=d } catch is CancellationError {} catch { if !Task.isCancelled { message="Could not load sample image." } } } }
        .onChange(of:category) { _,_ in reset() }
        .onChange(of:photoType) { _,_ in reset() }
        .onDisappear { job?.cancel(); job=nil; busy=false; person=nil; garment=nil; personPick=nil; garmentPick=nil; reset() }
    }
    private func clearImages() {
        job?.cancel();job=nil;busy=false;personPick=nil;garmentPick=nil;person=nil;samplePhoto=nil;garment=nil;reset()
    }
    private func reset() { consent=false; result=nil; message=nil }
    private func load(_ pick:PhotosPickerItem) async throws -> Data {
        guard let data = try await pick.loadTransferable(type:Data.self) else { throw BetaFailure("Could not load sample.") }
        try Task.checkCancellation()
        return try betaJPEG(data)
    }
    private func photoLabel(_ title:String,data:Data?) -> some View {
        VStack(spacing:8) {
            ZStack {
                RoundedRectangle(cornerRadius:16).fill(.secondary.opacity(0.10))
                if let data, let image = UIImage(data:data) { Image(uiImage:image).resizable().scaledToFit().padding(4) }
                else { Image(systemName:"plus").font(.largeTitle).foregroundStyle(Color.accentColor) }
            }.aspectRatio(3.0/4.0,contentMode:.fit)
            Text(title).font(.subheadline.weight(.semibold))
            Text(data == nil ? "Tap to add":"Tap to replace").font(.caption).foregroundStyle(.secondary)
        }.frame(maxWidth:.infinity).padding(8).background(.secondary.opacity(0.06),in:RoundedRectangle(cornerRadius:22))
    }
    private func generate() {
        guard let person, (catalogId != nil || garment != nil), consent, !busy else { return }
        busy=true; message=nil; consent=false
        job=Task { @MainActor in
            defer { if !Task.isCancelled { busy=false } }
            do {
                let data=try await BetaAPI.shared.render(person:person,garment:garment,category:category,photoType:photoType,catalogId:catalogId)
                try Task.checkCancellation()
                guard let source = CGImageSourceCreateWithData(data as CFData,nil),
                      let props = CGImageSourceCopyPropertiesAtIndex(source,0,nil) as? [CFString:Any],
                      let width=props[kCGImagePropertyPixelWidth] as? Int, let height=props[kCGImagePropertyPixelHeight] as? Int,
                      (1...2048).contains(width), (1...2048).contains(height),
                      let image=UIImage(data:data) else { throw BetaFailure("Unexpected preview dimensions.") }
                comparison="After";expanded=false;result=image
            } catch is CancellationError {} catch { if !Task.isCancelled { message=((error as? BetaFailure)?.errorDescription ?? "Cloud preview unavailable.") + " Your images are still here. Confirm consent to retry." } }
        }
    }
}
#endif

