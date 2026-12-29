import SwiftUI

/// Drop-in replacement for `AsyncImage(url:content:placeholder:)` that loads
/// through `MintLogoCache` instead of refetching on every appearance. The API
/// mirrors `AsyncImage`'s two-closure form: `content` receives the loaded image
/// (success), `placeholder` covers loading and failure. Call sites keep their
/// own `.frame`, `.clipShape`, and fallback styling unchanged.
///
/// Appearance and icon updates crossfade (250ms). The previous image is kept
/// visible while a replacement loads so remounts and URL refreshes don't flash
/// the placeholder.
private let cachedAsyncImageFadeDuration: TimeInterval = 0.25

struct CachedAsyncImage<Content: View, Placeholder: View>: View {
    private let url: URL?
    private let content: (Image) -> Content
    private let placeholder: () -> Placeholder

    @State private var image: UIImage?
    @State private var displayedURL: URL?

    init(
        url: URL?,
        @ViewBuilder content: @escaping (Image) -> Content,
        @ViewBuilder placeholder: @escaping () -> Placeholder
    ) {
        self.url = url
        self.content = content
        self.placeholder = placeholder
        // Seed from the memory cache so a previously-loaded logo shows on the
        // first frame, with no placeholder flash.
        let seeded = url.flatMap { MintLogoCache.shared.cachedImage(for: $0) }
        _image = State(initialValue: seeded)
        _displayedURL = State(initialValue: seeded != nil ? url : nil)
    }

    var body: some View {
        ZStack {
            placeholder()
                .opacity(image == nil ? 1 : 0)
            if let image {
                content(Image(uiImage: image))
                    .id(displayedURL?.absoluteString ?? "mint-logo")
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: cachedAsyncImageFadeDuration), value: image == nil)
        .animation(.easeInOut(duration: cachedAsyncImageFadeDuration), value: displayedURL?.absoluteString)
        .task(id: url) {
            guard let url else {
                withAnimation(.easeInOut(duration: cachedAsyncImageFadeDuration)) {
                    image = nil
                    displayedURL = nil
                }
                return
            }
            if let cached = MintLogoCache.shared.cachedImage(for: url) {
                guard displayedURL != url || image !== cached else { return }
                withAnimation(.easeInOut(duration: cachedAsyncImageFadeDuration)) {
                    image = cached
                    displayedURL = url
                }
                return
            }
            // Keep the previous frame while loading so URL refreshes and disk
            // hits don't blank to the placeholder mid-flight.
            let loaded = await MintLogoCache.shared.image(for: url)
            withAnimation(.easeInOut(duration: cachedAsyncImageFadeDuration)) {
                if let loaded {
                    image = loaded
                    displayedURL = url
                } else if displayedURL != url {
                    image = nil
                    displayedURL = nil
                }
            }
        }
    }
}
