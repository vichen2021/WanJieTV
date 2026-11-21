// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import Combine
import MarcoTVCore
import SwiftUI

public enum LivingRoomTab: String, CaseIterable, Identifiable {
    case discover = "发现"
    case live = "直播"
    case search = "搜索"
    case library = "片库"
    case settings = "设置"

    public var id: String { rawValue }
}

public struct ActivePlaybackSession: Identifiable, Hashable {
    public let id = UUID()
    public var site: CmsSite
    public var video: CmsVideo
    public var lineIndex: Int
    public var episodeIndex: Int
    public var initialSeekMs: Int
    public var isLiveStream: Bool
    public var liveFlatChannels: [LiveChannel]
    public var liveChannelIndex: Int
    public var libraryMemberID: UUID?

    public init(
        site: CmsSite,
        video: CmsVideo,
        lineIndex: Int,
        episodeIndex: Int,
        initialSeekMs: Int = 0,
        isLiveStream: Bool = false,
        liveFlatChannels: [LiveChannel] = [],
        liveChannelIndex: Int = 0,
        libraryMemberID: UUID? = nil
    ) {
        self.site = site
        self.video = video
        self.lineIndex = lineIndex
        self.episodeIndex = episodeIndex
        self.initialSeekMs = initialSeekMs
        self.isLiveStream = isLiveStream
        self.liveFlatChannels = liveFlatChannels
        self.liveChannelIndex = liveChannelIndex
        self.libraryMemberID = libraryMemberID
    }
}

@MainActor
public final class AppViewModel: ObservableObject {
    public let storage: TvStorageManager
    public let cmsClient: CmsClient
    public let proxyServer: LocalHeaderProxyServer
    public let rangeProxyServer: NetdiskRangeProxyServer
    public let netdiskService: NetdiskService
    public let webdavService: WebDavSyncService
    public let memberAccount: MemberAccount?
    public let cmsServices: CmsServiceClient?
    @Published public private(set) var cmsConfiguration: CmsServiceConfiguration?
    private var cmsConfigurationLoad: Task<(CmsServiceConfiguration?, CmsConfig?), Never>?
    private var officialConfiguration: CmsConfig?
    private var memberObservation: AnyCancellable?
    private var legacyMerge: Task<Void, Never>?
    private var progressTask: Task<Void, Never>?
    private var pendingProgress: (memberID: UUID, value: CmsHistoryProgress)?
    private var lastProgressSubmission: Date = .distantPast
    @Published public var libraryShowsFavorites = false
    @Published public var showAccountSettings = false

    @Published public var selectedTab: LivingRoomTab = .discover
    @Published public private(set) var config = CmsConfig()
    @Published public private(set) var subscriptions: [SubscriptionEntry] = []
    @Published public private(set) var watchHistory: [WatchHistoryItem] = []
    @Published public private(set) var preferences = PlaybackPreferences()
    @Published public var webdavConfig = WebDavConfig()
    @Published public private(set) var loggedInNetdiskDrives: Set<String> = []

    // Discover state
    @Published public private(set) var activeSite: CmsSite?
    @Published public private(set) var categories: [CmsCategory] = []
    @Published public var selectedCategoryId: String = ""
    @Published public private(set) var discoverVideos: [CmsVideo] = []
    @Published public private(set) var currentPage: Int = 1
    @Published public private(set) var totalPageCount: Int = 1
    @Published public private(set) var isLoadingDiscover = false
    @Published public private(set) var isLoadingMore = false
    @Published public var discoverError: String?
    @Published public var backdropPosterUrl: String = ""

    // Detail navigation & playback
    @Published public var selectedDetailContext: (site: CmsSite, video: CmsVideo)?
    @Published public var activePlayback: ActivePlaybackSession?

    // Live TV state
    @Published public var selectedLiveSourceIndex: Int = 0
    @Published public private(set) var liveGroups: [LiveGroup] = []
    @Published public var selectedLiveGroupIndex: Int = 0
    @Published public private(set) var isLoadingLive = false
    @Published public var liveError: String?

    // Global Search state
    @Published public var searchQuery: String = ""
    @Published public private(set) var searchBatches: [SiteSearchBatch] = []
    @Published public private(set) var isSearching = false

    // LAN QR, Netdisk & Modals
    @Published public var showSiteSwitcherSheet = false
    @Published public var showLanQrModal = false
    @Published public var showNetdiskSheet = false
    @Published public var selectedNetdiskDriveKey: String = "quark"
    @Published public private(set) var lanQrUrl: String = ""
    @Published public var statusBannerMessage: String?
    @Published public private(set) var isSyncingWebDav = false

    private var lanServer: LanConfigServer?
    private var searchTask: Task<Void, Never>?

    public init(
        storage: TvStorageManager = TvStorageManager(),
        cmsClient: CmsClient = CmsClient(),
        proxyServer: LocalHeaderProxyServer = LocalHeaderProxyServer(),
        rangeProxyServer: NetdiskRangeProxyServer = NetdiskRangeProxyServer(),
        netdiskService: NetdiskService = NetdiskService()
    ) {
        self.storage = storage
        self.cmsClient = cmsClient
        self.proxyServer = proxyServer
        self.rangeProxyServer = rangeProxyServer
        self.netdiskService = netdiskService
        self.webdavService = WebDavSyncService(storage: storage)
        let cmsOrigin = Bundle.main.object(forInfoDictionaryKey: "WJ_CMS_ORIGIN") as? String
        self.memberAccount = cmsOrigin.flatMap { MemberAccount(origin: $0, keychain: storage.keychain) }
        let versionCode = (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String).flatMap { Int($0) }
        self.cmsServices = cmsOrigin.flatMap { origin in
            versionCode.flatMap { CmsServiceClient(origin: origin, versionCode: $0) }
        }

        reloadLocalState()
        if let memberAccount {
            memberObservation = memberAccount.$profile.map { $0?.id }.removeDuplicates().sink { [weak self] memberID in
                self?.watchHistory = []
                self?.pendingProgress = nil
                self?.legacyMerge?.cancel()
                self?.legacyMerge = nil
                if memberID != nil { self?.scheduleLegacyMerge() }
            }
            Task { await memberAccount.restoreIfNeeded() }
        }
        Task {
            await loadCmsConfiguration()
        }
        Task {
            await performSelfHealingStartupIfNeeded()
        }
    }

    public var hasConfiguredSources: Bool {
        !config.sites.isEmpty || !config.lives.isEmpty || !config.depots.isEmpty
    }

    public var hasManagedContent: Bool { cmsServices != nil }

    @discardableResult
    public func loadCmsConfiguration() async -> Bool {
        guard let cmsServices else { return false }
        if let cmsConfigurationLoad { return await cmsConfigurationLoad.value.0 != nil }
        let load = Task<(CmsServiceConfiguration?, CmsConfig?), Never> {
            guard let configuration = try? await cmsServices.initialize() else { return (nil, nil) }
            guard let service = configuration.contentService else { return (configuration, nil) }
            return (configuration, try? await cmsServices.publishedContent(service))
        }
        cmsConfigurationLoad = load
        let (configuration, official) = await load.value
        cmsConfigurationLoad = nil
        guard let configuration else { return false }
        if officialConfiguration != official {
            searchTask?.cancel()
            searchBatches = []
            isSearching = false
            categories = []
            selectedCategoryId = ""
            discoverVideos = []
            isLoadingDiscover = false
            isLoadingMore = false
            liveGroups = []
            watchHistory = []
            pendingProgress = nil
        }
        cmsConfiguration = configuration
        officialConfiguration = official
        reloadLocalState()
        scheduleLegacyMerge()
        if activeSite != nil { await loadHomeForActiveSite() }
        if !config.supportedLives.isEmpty { await loadLiveCatalog(sourceIndex: 0) }
        return true
    }

    public func reloadLocalState() {
        subscriptions = storage.subscriptions()
        preferences = storage.preferences()
        webdavConfig = storage.loadWebDavConfig()
        loggedInNetdiskDrives = Set(storage.loggedInNetdiskDrives())
        config = officialConfiguration ?? (hasManagedContent ? CmsConfig() : storage.mergedConfig())

        let avail = config.publicAvailableSites
        if let match = avail.first(where: { $0.key == preferences.selectedSiteKey }) {
            activeSite = match
        } else if let fallback = avail.first(where: { !$0.isBannerNoticeSite }) ?? avail.first {
            activeSite = fallback
            storage.updatePreferences { $0.selectedSiteKey = fallback.key }
            preferences = storage.preferences()
        } else {
            activeSite = nil
        }

    }

    private func performSelfHealingStartupIfNeeded() async {
        guard !hasManagedContent else { return }
        if storage.needsSubscriptionContentRefresh {
            for sub in storage.subscriptions() where !sub.url.isEmpty && sub.rawContent.isEmpty {
                if let (raw, _) = try? await cmsClient.fetchConfig(from: sub.url, defaultName: sub.name) {
                    _ = try? storage.upsertSubscription(
                        name: sub.name,
                        url: sub.url,
                        rawContent: raw,
                        warehouseUrl: sub.warehouseUrl,
                        activeDepotName: sub.activeDepotName
                    )
                }
            }
            reloadLocalState()
        }
        if webdavConfig.isConfigured && webdavConfig.autoSync {
            _ = try? await webdavService.syncNow()
            reloadLocalState()
        }
        if activeSite != nil && discoverVideos.isEmpty {
            await loadHomeForActiveSite()
        }
        if !config.supportedLives.isEmpty && liveGroups.isEmpty {
            await loadLiveCatalog(sourceIndex: 0)
        }
    }

    // MARK: - Site & Multi-Depot Switching

    public func selectSite(_ site: CmsSite) {
        guard site.supported else {
            statusBannerMessage = site.unsupportedReason
            return
        }
        activeSite = site
        storage.updatePreferences { $0.selectedSiteKey = site.key }
        preferences = storage.preferences()
        selectedCategoryId = ""
        Task {
            await loadHomeForActiveSite()
        }
    }

    public func switchDepot(_ depot: CmsDepot) async {
        isLoadingDiscover = true
        discoverError = nil
        do {
            let (rawText, _) = try await cmsClient.fetchDepotConfig(depot)
            let parentSub = subscriptions.first { $0.id == depot.subscriptionId } ?? subscriptions.first
            let warehouse = parentSub?.warehouseUrl.isEmpty == false ? (parentSub?.warehouseUrl ?? "") : (parentSub?.url ?? "")
            _ = try storage.upsertSubscription(
                name: depot.name,
                url: depot.url,
                rawContent: rawText,
                warehouseUrl: warehouse,
                activeDepotName: depot.name
            )
            if !depot.subscriptionId.isEmpty, let oldParent = parentSub {
                var all = storage.subscriptions()
                if let idx = all.firstIndex(where: { $0.activeDepotName == depot.name }) {
                    all[idx].depots = oldParent.depots
                    storage.saveSubscriptions(all)
                }
            }
            reloadLocalState()
            statusBannerMessage = "已切换至仓库：\(depot.name)"
            await loadHomeForActiveSite()
        } catch {
            discoverError = error.localizedDescription
        }
        isLoadingDiscover = false
    }

    public func importSubscriptionFromUrl(_ rawUrl: String, name: String = "") async throws {
        let normalized = CmsParser.extractAndNormalizeUrl(rawUrl)
        guard !normalized.isEmpty else {
            throw MarcoError.invalidFormat("请输入有效的 HTTP(S) 配置地址")
        }
        let (fetchedRaw, firstCfg) = try await cmsClient.fetchConfig(from: normalized, defaultName: name)
        if firstCfg.isMultiDepotOnly, let firstDepot = firstCfg.depots.first {
            let (depotRaw, _) = try await cmsClient.fetchDepotConfig(firstDepot)
            _ = try storage.upsertSubscription(
                name: name.isEmpty ? firstDepot.name : name,
                url: firstDepot.url,
                rawContent: depotRaw,
                warehouseUrl: normalized,
                activeDepotName: firstDepot.name
            )
            var subs = storage.subscriptions()
            if !subs.isEmpty {
                subs[0].depots = firstCfg.depots
                storage.saveSubscriptions(subs)
            }
        } else {
            _ = try storage.upsertSubscription(name: name, url: normalized, rawContent: fetchedRaw)
        }
        reloadLocalState()
        await loadHomeForActiveSite()
        if !config.supportedLives.isEmpty {
            await loadLiveCatalog(sourceIndex: 0)
        }
    }

    // MARK: - Discover & Pagination

    public func loadHomeForActiveSite() async {
        guard let site = activeSite else {
            categories = []
            discoverVideos = []
            isLoadingDiscover = false
            return
        }
        isLoadingDiscover = true
        discoverError = nil
        do {
            let payload = try await cmsClient.fetchHome(site: site)
            guard activeSite == site else { return }
            categories = payload.categories
            discoverVideos = payload.listing.videos
            currentPage = payload.listing.page
            totalPageCount = payload.listing.pageCount
            if let firstPoster = discoverVideos.first(where: { !$0.poster.isEmpty })?.poster {
                backdropPosterUrl = firstPoster
            }
        } catch {
            guard activeSite == site else { return }
            discoverError = error.localizedDescription
        }
        isLoadingDiscover = false
    }

    public func selectCategory(_ categoryId: String) async {
        selectedCategoryId = categoryId
        guard let site = activeSite else { return }
        if categoryId.isEmpty {
            await loadHomeForActiveSite()
            return
        }
        isLoadingDiscover = true
        discoverError = nil
        do {
            let listing = try await cmsClient.fetchCategory(site: site, categoryId: categoryId, page: 1)
            discoverVideos = listing.videos
            currentPage = listing.page
            totalPageCount = listing.pageCount
        } catch {
            discoverError = error.localizedDescription
        }
        isLoadingDiscover = false
    }

    public func loadMoreDiscoverIfNeeded(currentVideo: CmsVideo) async {
        guard !isLoadingDiscover, !isLoadingMore, currentPage < totalPageCount, let site = activeSite else {
            return
        }
        guard let idx = discoverVideos.firstIndex(where: { $0.id == currentVideo.id }),
              idx >= max(0, discoverVideos.count - 6)
        else {
            return
        }
        isLoadingMore = true
        let nextPage = currentPage + 1
        if let nextListing = try? await cmsClient.fetchCategory(
            site: site,
            categoryId: selectedCategoryId,
            page: nextPage
        ) {
            let existingIds = Set(discoverVideos.map(\.id))
            let fresh = nextListing.videos.filter { !existingIds.contains($0.id) }
            discoverVideos.append(contentsOf: fresh)
            currentPage = nextPage
            totalPageCount = max(totalPageCount, nextListing.pageCount)
        }
        isLoadingMore = false
    }

    // MARK: - Live TV

    public func loadLiveCatalog(sourceIndex: Int) async {
        let lives = config.supportedLives
        guard lives.indices.contains(sourceIndex) else {
            liveGroups = []
            return
        }
        selectedLiveSourceIndex = sourceIndex
        selectedLiveGroupIndex = 0
        isLoadingLive = true
        liveError = nil
        do {
            liveGroups = try await cmsClient.fetchLiveGroups(for: lives[sourceIndex])
        } catch {
            liveError = error.localizedDescription
        }
        isLoadingLive = false
    }

    public func startLivePlayback(channel: LiveChannel) {
        let allChannels = liveGroups.flatMap(\.channels)
        let flatIdx = allChannels.firstIndex(of: channel) ?? 0
        let liveSite = CmsSite(
            key: "live_tv",
            name: "电视直播",
            type: 1,
            api: "http://127.0.0.1/live"
        )
        let video = CmsVideo(
            id: channel.id,
            title: channel.name,
            poster: channel.logo,
            remarks: channel.group,
            lines: [CmsLine(name: channel.group, episodes: channel.episodes)]
        )
        activePlayback = ActivePlaybackSession(
            site: liveSite,
            video: video,
            lineIndex: 0,
            episodeIndex: 0,
            initialSeekMs: 0,
            isLiveStream: true,
            liveFlatChannels: allChannels,
            liveChannelIndex: flatIdx
        )
    }

    // MARK: - Concurrent Multi-Site Search

    public func triggerGlobalSearch() {
        let kw = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !kw.isEmpty else { return }
        storage.addSearchKeyword(kw)
        searchTask?.cancel()
        searchBatches = []
        isSearching = true

        let sitesSnapshot = config.publicAvailableSites
        searchTask = Task { [weak self] in
            guard let client = self?.cmsClient else { return }
            _ = await client.searchAllSites(sites: sitesSnapshot, keyword: kw) { [weak self] batch in
                await MainActor.run { [weak self] in
                    guard let strongSelf = self, !Task.isCancelled else { return }
                    strongSelf.searchBatches.append(batch)
                }
            }
            if !Task.isCancelled {
                self?.isSearching = false
            }
        }
    }

    // MARK: - History, Favorites & Playback Persistence

    public func startVodPlayback(site: CmsSite, video: CmsVideo, lineIndex: Int, episodeIndex: Int, resumeMs: Int = 0) {
        let skipIntroMs = preferences.skipIntroSec * 1000
        let effectiveSeek = resumeMs > 0 ? resumeMs : skipIntroMs
        activePlayback = ActivePlaybackSession(
            site: site,
            video: video,
            lineIndex: lineIndex,
            episodeIndex: episodeIndex,
            initialSeekMs: effectiveSeek,
            isLiveStream: false,
            libraryMemberID: memberAccount?.profile?.id
        )
    }

    public func navigateToAccount() {
        showAccountSettings = true
        selectedTab = .settings
    }

    public func libraryIdentity(site: CmsSite, videoID: String) -> CmsLibraryIdentity? {
        guard officialConfiguration?.sites.contains(site) == true else { return nil }
        return CmsLibraryIdentity(sourceKey: site.key, itemId: videoID)
    }

    public func openLibraryItem(_ identity: CmsLibraryIdentity, title: String) {
        guard let site = officialConfiguration?.sites.first(where: { $0.key == identity.sourceKey && $0.supported }) else {
            statusBannerMessage = "该内容暂时无法打开"
            return
        }
        selectedDetailContext = (site, CmsVideo(id: identity.itemId, title: title))
    }

    public func recordPlaybackProgress(
        site: CmsSite,
        video: CmsVideo,
        lineName: String,
        episodeName: String,
        positionMs: Int,
        durationMs: Int,
        memberID: UUID?,
        force: Bool
    ) {
        guard let memberID,
              memberAccount?.profile?.id == memberID,
              let identity = libraryIdentity(site: site, videoID: video.id) else { return }
        let now = Date()
        guard force || now.timeIntervalSince(lastProgressSubmission) >= 30 else { return }
        lastProgressSubmission = now
        let progress = CmsHistoryProgress(
            identity: identity, title: video.title, episode: episodeName, source: lineName,
            positionMs: positionMs, durationMs: durationMs, playedAt: now
        )
        pendingProgress = (memberID, progress)
        guard progressTask == nil else { return }
        progressTask = Task {
            defer { progressTask = nil }
            while let update = pendingProgress {
                pendingProgress = nil
                guard let account = memberAccount, account.profile?.id == update.memberID else { continue }
                do {
                    try await account.recordHistory(update.value)
                } catch {
                    if account.profile?.id == update.memberID {
                        statusBannerMessage = "观看进度尚未保存"
                    }
                }
            }
        }
    }

    public func rememberHistory(_ item: WatchHistoryItem, owner: UUID) {
        guard memberAccount?.profile?.id == owner else { return }
        watchHistory.removeAll { $0.key == item.key }
        watchHistory.insert(item, at: 0)
        if watchHistory.count > 20 { watchHistory.removeLast() }
    }

    private func scheduleLegacyMerge() {
        guard legacyMerge == nil else { return }
        legacyMerge = Task { [weak self] in
            // Let the account's published identity and phase settle together.
            await Task.yield()
            guard let self, !Task.isCancelled else { return }
            await self.mergeLegacyLibrary()
            if !Task.isCancelled { self.legacyMerge = nil }
        }
    }

    private func mergeLegacyLibrary() async {
        guard let account = memberAccount, let owner = account.profile?.id,
              let service = cmsConfiguration?.contentService,
              let url = cmsServices?.publishedContentURL(service),
              let official = officialConfiguration else { return }
        let configured = storage.mergedConfig().sites
        let approved = Set(storage.subscriptions().filter {
            !$0.isPrivate && $0.enabled && $0.warehouseUrl.isEmpty && URL(string: $0.url) == url
        }.map(\.id))
        let keys = Set(official.sites.compactMap { site -> String? in
            let matches = configured.filter { $0.key == site.key }
            guard matches.count == 1, let legacy = matches.first,
                  approved.contains(legacy.subscriptionId), legacy.api == site.api,
                  legacy.type == site.type else { return nil }
            return site.key
        })
        let favorites = storage.favorites().filter { keys.contains($0.site) }
        let history = storage.watchHistory().filter { keys.contains($0.site) && $0.updated > 0 }
        guard !favorites.isEmpty || !history.isEmpty else { return }
        do {
            guard try account.claimLegacyLibrary(owner: owner) else { return }
            for favorite in favorites {
                guard !Task.isCancelled, account.profile?.id == owner else { return }
                guard let identity = CmsLibraryIdentity(sourceKey: favorite.site, itemId: favorite.id) else { continue }
                if try await account.setFavorite(identity, title: String(favorite.title.prefix(255)), enabled: true) {
                    guard account.profile?.id == owner else { return }
                    storage.removeFavorite(site: favorite.site, id: favorite.id)
                }
            }
            for row in history {
                guard !Task.isCancelled, account.profile?.id == owner else { return }
                guard let identity = CmsLibraryIdentity(sourceKey: row.site, itemId: row.id),
                      !row.episode.isEmpty else { continue }
                let progress = CmsHistoryProgress(
                    identity: identity, title: String(row.title.prefix(255)),
                    episode: String(row.episode.prefix(255)), source: String(row.line.prefix(255)),
                    positionMs: row.position, durationMs: row.duration,
                    playedAt: Date(timeIntervalSince1970: Double(row.updated) / 1000)
                )
                try await account.recordHistory(progress)
                guard account.profile?.id == owner else { return }
                storage.removeWatchHistory(site: row.site, id: row.id)
            }
        } catch {
            // Keep unmatched or unconfirmed records for the same account to retry.
        }
    }

    public func updatePlaybackPreferences(_ mutate: (inout PlaybackPreferences) -> Void) {
        storage.updatePreferences(mutate)
        preferences = storage.preferences()
    }

    // MARK: - 4K Netdisk Accounts & LAN QR Server & WebDAV Sync

    public func openNetdiskSheet(preferredDriveKey: String? = nil) {
        if let key = preferredDriveKey, NetdiskDriveInfo.info(for: key) != nil {
            selectedNetdiskDriveKey = key
        }
        showNetdiskSheet = true
    }

    public func saveNetdiskCredential(driveKey: String, credential: String) throws {
        try storage.setNetdiskCredential(credential, for: driveKey)
        loggedInNetdiskDrives = Set(storage.loggedInNetdiskDrives())
        if let info = NetdiskDriveInfo.info(for: driveKey) {
            statusBannerMessage = "\(info.tvName)（\(info.providerName)）授权成功"
        }
    }

    public func logoutNetdisk(driveKey: String) {
        try? storage.removeNetdiskCredential(for: driveKey)
        loggedInNetdiskDrives = Set(storage.loggedInNetdiskDrives())
        let proxy = rangeProxyServer
        Task {
            await proxy.revokeAll()
        }
        if let info = NetdiskDriveInfo.info(for: driveKey) {
            statusBannerMessage = "已退出 \(info.tvName)"
        }
    }

    public func openLanQrModal() {
        showLanQrModal = true
        Task {
            await startOrRefreshLanServer()
        }
    }

    public func closeLanQrModal() {
        showLanQrModal = false
        lanServer?.stop()
        lanServer = nil
    }

    public func startOrRefreshLanServer() async {
        lanServer?.stop()
        let server = LanConfigServer(
            storage: storage,
            syncService: webdavService,
            cmsClient: cmsClient
        ) { [weak self] event in
            Task { @MainActor [weak self] in
                guard let strongSelf = self else { return }
                strongSelf.statusBannerMessage = event.message
                strongSelf.reloadLocalState()
                await strongSelf.loadHomeForActiveSite()
            }
        }
        if let _ = try? await server.start() {
            lanServer = server
            let host = LanConfigServer.discoverLanAddresses().first ?? "127.0.0.1"
            lanQrUrl = server.configureUrl(forHost: host)
        }
    }

    public func triggerManualWebDavSync() async {
        isSyncingWebDav = true
        defer { isSyncingWebDav = false }
        do {
            try storage.saveWebDavConfig(webdavConfig)
            let summary = try await webdavService.syncNow()
            reloadLocalState()
            statusBannerMessage = "云同步完成：历史 \(summary.historyCount) · 收藏 \(summary.favoriteCount) · 订阅 \(summary.subscriptionCount)"
            if discoverVideos.isEmpty {
                await loadHomeForActiveSite()
            }
        } catch {
            webdavConfig = storage.loadWebDavConfig()
            statusBannerMessage = error.localizedDescription
        }
    }
}
