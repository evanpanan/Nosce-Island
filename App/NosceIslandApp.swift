import SwiftUI
import WidgetKit

@main struct NosceIslandApp: App {
    @StateObject private var store = MarketStore()
    @AppStorage("appearanceV1") private var appearance = "dark"
    @AppStorage(IslandLanguage.preference) private var language = "system"
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            ContentView().environmentObject(store).environmentObject(store.commerce)
                .modifier(IslandInvitationHandler(commerce: store.commerce))
                .environment(\.locale, IslandLanguage.locale)
                .onChange(of: language) { selected in
                    IslandLanguage.sharedDefaults?.set(selected, forKey: IslandLanguage.preference)
                    WidgetCenter.shared.reloadAllTimelines()
                    if store.activityRunning { Task { await store.updateActivity() } }
                }
                .preferredColorScheme(appearance == "system" ? nil : appearance == "light" ? .light : .dark)
                .onChange(of: phase) { newPhase in
                    if newPhase == .active { store.startRefreshing(); Task { await store.commerce.start() } }
                    else { store.stopRefreshing() }
                }
                .onOpenURL { _ in store.syncActivityState() }
        }
    }
}
