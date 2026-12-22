# SWAY design system 2.0 — native navigation and discovery

First implementation pass, stacked on the debug retailer pilot (#18). The same brand palette is applied to both platforms: ivory `#F8F5EF`, forest `#294B3D`, midnight `#141A18`, champagne `#E6CC9F`, with warm neutral surfaces. Native platform components remain the source of navigation behavior rather than a custom bottom button row.

- iOS: SwiftUI `TabView` + system symbols, native tab selection and system appearance. iOS 26 Liquid Glass is expected when built against the current SDK and run on supported devices; older devices use the system fallback. No simulated glass or iOS-only experimental APIs. Retailer pilot remains a debug-only full-screen destination; leaving it clears developer session state. The upper tabs retain their animated selection and header-swipe gesture.
- Android: Material 3 `NavigationBar`/`NavigationBarItem`, `SecondaryTabRow`, filled text field, borderless rounded category chips, and tonal retailer entry. The native navigation item keeps Discover selected within the retailer subflow. No BOM/library version changes. Existing custom icon art remains in use.
- Both: full-width fashion imagery in retailer results, spring drag feedback with undo/pass/save/love, bottom-sheet filters, sample disclosures, and clearer empty-state recovery. The category/search reset does not reset votes or budget. iOS retail drag suppresses visual motion with Reduce Motion enabled; Android uses Compose's system animation duration policy. Live retailer data, access codes, privacy gating, and server-side permissions are unchanged.

## Validation before merge

- Build Android debug **and** release and iOS debug **and** release using your existing native toolchains. Verify the debug retailer entry is absent in release builds. No SDK or dependency was upgraded in this patch.
- Check iOS 26 appearance on a device built with the current SDK, older supported iOS fallback, Android phone sizes and font scaling, VoiceOver/TalkBack labels and selected state, light/dark contrast, system navigation insets, Reduce Motion, and portrait/landscape scrolling.
- Tap each primary tab; navigate back from retailer and sample Mirror. Verify header-only horizontal feed switching does not conflict with product swipes. Check tap alternatives, undo, empty-result filter recovery, sheet dismissal, retailer search, keyboard, loading and error states.
- Verify retailer session clears when exiting, consent gates generation, approved-only garments, no embedded credentials and no changes to beta quotas. Use only approved sample imagery and authorized retailer listings.
- Node backend suite is a regression check, not native UI validation. Actual device layout, accessibility, frame rate, live retailer availability, and GPU inference are not validated here.

## Next passes

Design-system refinement with screen captures from both devices, wider adaptive grids / size classes, image loading performance and instrumentation, and usability testing with the initial cohort. No claim of real-time inference, accurate physical fit, live AR, or an agentic stylist is made by this UI patch.
