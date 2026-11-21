// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import MarcoTVCore
import SwiftUI

public struct LibraryView: View {
    @EnvironmentObject private var appModel: AppViewModel

    public init() {}

    public var body: some View {
        Group {
            if let account = appModel.memberAccount {
                MemberLibraryView(account: account)
            } else {
                Text("片库暂不可用").font(TvFont.body)
            }
        }
        .padding(.horizontal, 56)
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

@MainActor
private struct MemberLibraryView: View {
    @EnvironmentObject private var appModel: AppViewModel
    @ObservedObject var account: MemberAccount
    @State private var history: [CmsHistoryEntry] = []
    @State private var favorites: [CmsFavorite] = []
    @State private var totalCount = 0
    @State private var rowsOwner: UUID?
    @State private var rowsShowFavorites = false
    @State private var working = false
    @State private var loaded = false
    @State private var error: String?
    @State private var showClear = false
    @State private var deleteHistory: CmsHistoryEntry?
    @State private var resultID = UUID()
    @State private var retry = UUID()
    @FocusState private var primaryActionFocused: Bool

    private struct Context: Equatable {
        let accountID: UUID?
        let favorites: Bool
        let retry: UUID
    }

    private var contextID: Context {
        Context(accountID: account.profile?.id, favorites: appModel.libraryShowsFavorites, retry: retry)
    }

    private var rowsAreCurrent: Bool {
        rowsOwner != nil && rowsOwner == account.profile?.id &&
            rowsShowFavorites == appModel.libraryShowsFavorites
    }

    var body: some View {
        if account.profile == nil {
            HStack(spacing: 18) {
                if account.phase == .initial || account.phase == .working {
                    ProgressView("正在读取账号")
                } else {
                    Text("登录后查看收藏和观看历史").font(TvFont.body)
                    Button("登录") { appModel.navigateToAccount() }
                        .buttonStyle(TvPillButtonStyle(prominent: true))
                        .focused($primaryActionFocused)
                }
            }
            .onAppear { primaryActionFocused = true }
            .onChange(of: account.phase) { _ in primaryActionFocused = true }
        } else {
            library
        }
    }

    private var library: some View {
        VStack(alignment: .leading, spacing: 22) {
            HStack(spacing: 12) {
                Button("观看历史") { appModel.libraryShowsFavorites = false }
                    .buttonStyle(TvPillButtonStyle(active: !appModel.libraryShowsFavorites))
                Button("我的收藏") { appModel.libraryShowsFavorites = true }
                    .buttonStyle(TvPillButtonStyle(active: appModel.libraryShowsFavorites))
                Spacer()
                if rowsAreCurrent && !appModel.libraryShowsFavorites && !history.isEmpty {
                    Button("清空") { showClear = true }
                        .buttonStyle(TvPillButtonStyle(compact: true, destructive: true))
                        .disabled(working)
                }
            }

            if let error {
                HStack(spacing: 16) {
                    Text(verbatim: error).font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                    Button("重新加载") { retry = UUID() }
                        .buttonStyle(TvPillButtonStyle(compact: true))
                }
            }

            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    if rowsAreCurrent && appModel.libraryShowsFavorites {
                        ForEach(favorites) { row in
                            libraryRow(row.vodName, identity: row.identity, icon: "heart.slash", label: "取消收藏") {
                                performMutation { try await account.removeFavorite(row) }
                            }
                        }
                    } else if rowsAreCurrent {
                        ForEach(history) { row in
                            libraryRow(row.vodName, episode: row.fj, progress: row.progress,
                                       identity: row.identity, icon: "trash", label: "删除观看记录") {
                                deleteHistory = row
                            }
                        }
                    }
                    if working && !loaded {
                        ProgressView("正在加载")
                    } else if loaded && rowsAreCurrent && rowCount == 0 {
                        Text(appModel.libraryShowsFavorites ? "暂无收藏" : "暂无观看历史")
                            .font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                    }
                    if rowsAreCurrent && rowCount < totalCount {
                        Button("加载更多") { Task { await load(append: true) } }
                            .buttonStyle(TvPillButtonStyle())
                            .disabled(working)
                    }
                }
                .padding(.vertical, 12)
            }
        }
        .task(id: contextID) {
            resultID = UUID()
            working = false
            rowsOwner = nil
            deleteHistory = nil
            showClear = false
            history = []
            favorites = []
            totalCount = 0
            loaded = false
            await load(append: false)
        }
        .confirmationDialog("清空观看历史？", isPresented: $showClear, titleVisibility: .visible) {
            Button("清空", role: .destructive) { performMutation { try await account.clearHistory() } }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog(
            "删除《\(deleteHistory?.vodName ?? "该影片")》的观看记录？",
            isPresented: Binding(get: { deleteHistory != nil }, set: { if !$0 { deleteHistory = nil } }),
            titleVisibility: .visible,
            presenting: deleteHistory
        ) { row in
            Button("删除", role: .destructive) { performMutation { try await account.removeHistory(row.id) } }
            Button("取消", role: .cancel) {}
        }
    }

    private var rowCount: Int { appModel.libraryShowsFavorites ? favorites.count : history.count }

    private func libraryRow(
        _ title: String?, episode: String? = nil, progress: Double? = nil,
        identity: CmsLibraryIdentity?, icon: String, label: String, remove: @escaping () -> Void
    ) -> some View {
        let name = title.flatMap { $0.isEmpty ? nil : $0 } ?? "未命名内容"
        return HStack(spacing: 14) {
            VStack(alignment: .leading, spacing: 6) {
                if let identity {
                    Button { appModel.openLibraryItem(identity, title: name) } label: {
                        Text(verbatim: name)
                    }
                    .buttonStyle(TvPillButtonStyle())
                } else {
                    Text(verbatim: name).font(TvFont.button)
                    Text("暂时无法播放").font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                }
                if let episode, !episode.isEmpty {
                    Text(verbatim: episode).font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                }
                if let progress {
                    ProgressView(value: progress)
                        .frame(maxWidth: 360)
                        .accessibilityLabel("观看进度")
                }
            }
            Spacer()
            Button(action: remove) {
                Image(systemName: icon)
                    .frame(minWidth: 56, minHeight: 56)
                    .accessibilityLabel("\(label)《\(name)》")
            }
            .buttonStyle(TvPillButtonStyle(compact: true))
            .disabled(working)
        }
    }

    private func load(append: Bool) async {
        guard !working, let memberID = account.profile?.id else { return }
        working = true
        error = nil
        let id = UUID()
        resultID = id
        let showFavorites = appModel.libraryShowsFavorites
        let offset = append ? rowCount : 0
        func canApply() -> Bool {
            !Task.isCancelled && resultID == id && account.profile?.id == memberID &&
              appModel.libraryShowsFavorites == showFavorites
        }
        defer { if resultID == id { working = false } }
        do {
            if showFavorites {
                let page = try await account.favoritePage(offset: offset)
                guard canApply() else { return }
                favorites = append ? favorites + page.items : page.items
                totalCount = page.totalCount
            } else {
                let page = try await account.historyPage(offset: offset)
                guard canApply() else { return }
                history = append ? history + page.items : page.items
                totalCount = page.totalCount
            }
            rowsOwner = memberID
            rowsShowFavorites = showFavorites
            loaded = true
        } catch {
            if canApply() { error = "暂时无法加载片库" }
        }
    }

    private func performMutation(_ work: @escaping () async throws -> Void) {
        guard !working, let memberID = account.profile?.id else { return }
        working = true
        Task {
            do {
                guard account.profile?.id == memberID else { return }
                try await work()
                guard account.profile?.id == memberID else { return }
                working = false
                await load(append: false)
            } catch {
                if account.profile?.id == memberID {
                    error = "操作失败，请重试"
                    working = false
                }
            }
        }
    }
}
