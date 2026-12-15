import SwiftUI
import PhotosUI
import MirrorShared

@main struct MirrorApp: App { var body: some Scene { WindowGroup { DiscoverView() } } }
struct DiscoverView: View {
    @State private var session = Session()
    @AppStorage("sway.discovery.v1") private var snapshot = ""
    @State private var category = "All"
    @State private var budget = 150.0
    @State private var photo: PhotosPickerItem?
    @State private var preview: UIImage?
    @State private var showProfile = false
    @State private var photoError = false
    private func refresh() { snapshot = session.snapshot(); revision += 1 }
    private func syncControls() { category = session.category; budget = Double(session.budgetCents) / 100 }
    @State private var revision = 0
    @State private var offset = CGSize.zero
    @State private var showingSaved = false
    private let ivory = Color(red: 0.96, green: 0.95, blue: 0.92)
    private let forest = Color(red: 0.16, green: 0.24, blue: 0.20)
    var body: some View {
        let _ = revision
        VStack(alignment: .leading, spacing: 18) {
            HStack { Text("sway.").font(.system(size: 46, design: .serif)); Spacer(); Button(showingSaved ? "Discover" : "Saved \(session.savedCount())") { showingSaved.toggle() } }
            Text(showingSaved ? "YOUR COLLECTION" : "THE DAILY EDIT").font(.caption).tracking(3)
            Button("Your fitting profile") { showProfile = true }
            if !showingSaved {
                Picker("Category", selection: $category) { ForEach(["All", "Jackets", "Shirts", "Pants"], id: \.self) { Text($0) } }.pickerStyle(.segmented)
                HStack { Text("Budget $\(Int(budget))"); Slider(value: $budget, in: 25...250, step: 5) }
            }
            if showingSaved { Text(session.savedTitles().isEmpty ? "Your saved looks appear here." : session.savedTitles()); Spacer() }
            else if let product = session.current() {
                RoundedRectangle(cornerRadius: 30).fill(Color(red:0.84,green:0.83,blue:0.77))
                    .overlay { VStack(spacing: 16) { Image(systemName:"tshirt").font(.system(size:80,weight:.ultraLight)); Text("SAMPLE LOOK").tracking(4) } }
                    .offset(offset).rotationEffect(.degrees(Double(offset.width/25)))
                    .gesture(DragGesture().onChanged { offset = $0.translation }.onEnded { value in
                        if value.translation.height < -100 && abs(value.translation.height) > abs(value.translation.width) { vote(.love) }
                        else if value.translation.width > 100 { vote(.like) }
                        else if value.translation.width < -100 { vote(.pass) }
                        else { withAnimation(.spring()) { offset = .zero } }
                    })
                Text(product.title).font(.system(size:32,design:.serif))
                Text("Illustrative catalog · \(Double(product.cents)/100, specifier: "%.2f") USD").font(.subheadline)
                HStack { Button("Pass") { vote(.pass) }; Spacer(); Button("Love") { vote(.love) }; Spacer(); Button("Save") { vote(.like) }.buttonStyle(.borderedProminent) }.buttonStyle(.bordered)
            } else { Text("Your edit is complete").font(.title); Spacer() }
            Button("Undo last swipe") { session.undo(); refresh() }
            Text("Prototype · no live catalog or AI rendering").font(.caption2)
        }.padding(24).background(ivory.ignoresSafeArea()).tint(forest)
        .task { session.restore(value: snapshot); syncControls(); revision += 1 }
        .onChange(of: category) { _, value in session.updateCategory(value: value); refresh() }
        .onChange(of: budget) { _, value in session.updateBudget(cents: Int32(value * 100)); refresh() }
        .sheet(isPresented: $showProfile) {
            VStack(spacing: 20) {
                Text("Your fitting profile").font(.title)
                if let preview { Image(uiImage: preview).resizable().scaledToFit().frame(maxHeight: 340) }
                PhotosPicker(selection: $photo, matching: .images) { Label("Choose full-body photo", systemImage: "photo") }
                Text("Preview only. Photo stays in this session and is not uploaded.").font(.caption)
                if photoError { Text("Unable to load photo. Try another.") }
                Button("Remove photo") { photo = nil; preview = nil }
                Button("Reset saved preferences", role: .destructive) { session.reset(); syncControls(); refresh() }
                Button("Done") { showProfile = false }
            }.padding().task(id: photo) {
                preview = nil; photoError = false
                guard let photo else { return }
                do { let data = try await photo.loadTransferable(type: Data.self); guard !Task.isCancelled else { return }; if let data, data.count <= 20_000_000, let image = UIImage(data: data) { preview = image } else { photoError = true } } catch { if !Task.isCancelled { photoError = true } }
            }
        }
    }
    private func vote(_ value: Vote) { session.vote(vote:value); withAnimation(.spring()) { refresh(); offset = .zero } }
}
