// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import MarcoTVCore
import SwiftUI

@MainActor
struct CmsServicesView: View {
    let client: CmsServiceClient
    let account: MemberAccount?
    let navigate: (CmsServiceDestination) -> Void

    @EnvironmentObject private var appModel: AppViewModel
    @State private var navigation: [CmsServiceDestination]?
    @State private var loading = true
    @State private var checkingVersion = false
    @State private var checkedVersion: CmsServiceVersion?
    @State private var versionMessage: String?
    @State private var showFeedback = false
    @State private var showVersionCode = false

    var body: some View {
        VStack(alignment: .leading, spacing: 22) {
            if loading {
                ProgressView("正在读取服务")
            } else if navigation == nil {
                Text("暂时无法读取服务").font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                Button("重试") { Task { await loadNavigation() } }
                    .buttonStyle(TvPillButtonStyle(prominent: true))
            }

            let links = navigation ?? appModel.cmsConfiguration?.destinations ?? []
            ForEach(links.filter { $0 != .feedback && $0 != .version && $0 != .downloads }, id: \.self) { destination in
                Button(title(destination)) { navigate(destination) }
                    .buttonStyle(TvPillButtonStyle())
            }

            Button("意见反馈") {
                if account?.phase == .signedIn {
                    showFeedback = true
                } else {
                    navigate(.account)
                }
            }
            .buttonStyle(TvPillButtonStyle())

            Button("检查更新") {
                Task { await checkVersion() }
            }
            .buttonStyle(TvPillButtonStyle())
            .disabled(checkingVersion)
            if checkingVersion {
                ProgressView("正在检查更新")
            } else if let message = versionMessage {
                Text(verbatim: message).font(TvFont.body).foregroundColor(TvTheme.secondaryText)
            } else if let version = checkedVersion ?? appModel.cmsConfiguration?.version {
                versionResult(version)
            }
        }
        .frame(maxWidth: 860, minHeight: 520, alignment: .topLeading)
        .padding(.horizontal, 16)
        .focusSection()
        .task { await loadNavigation() }
        #if os(tvOS)
        .fullScreenCover(isPresented: $showFeedback) { feedbackForm }
        .fullScreenCover(isPresented: $showVersionCode) { versionCodeForm }
        #else
        .sheet(isPresented: $showFeedback) { feedbackForm }
        .sheet(isPresented: $showVersionCode) { versionCodeForm }
        #endif
    }

    @ViewBuilder
    private var feedbackForm: some View {
        if let account {
            CmsFeedbackForm(account: account)
        }
    }

    @ViewBuilder
    private var versionCodeForm: some View {
        if let version = checkedVersion ?? appModel.cmsConfiguration?.version,
           let page = client.browserPage(version) {
            TvAccountFormPage(title: "打开更新页面", message: page.host) {
                QrCodeImageView(payload: page.absoluteString, size: 248)
                    .accessibilityLabel("更新页面二维码")
                Text("用手机扫描二维码").font(TvFont.body).foregroundColor(TvTheme.secondaryText)
            }
        }
    }

    @ViewBuilder
    private func versionResult(_ version: CmsServiceVersion) -> some View {
        if version.isSupported == false {
            Text("当前发行版本暂不支持在线检查")
                .font(TvFont.body).foregroundColor(TvTheme.secondaryText)
        } else if version.hasUpdate {
            let detail = version.versionName ?? String(version.versionCode)
            Text(version.isForce ? "需更新至 \(detail)" : "新版本 \(detail)")
                .font(TvFont.sectionTitle)
            if let description = version.description, !description.isEmpty {
                Text(verbatim: String(description.prefix(4000)))
                    .font(TvFont.body).foregroundColor(TvTheme.secondaryText)
            }
            if client.browserPage(version) != nil {
                Button("打开更新页面") { showVersionCode = true }
                    .buttonStyle(TvPillButtonStyle(prominent: true))
            }
        } else {
            Text("暂无新版本").font(TvFont.body).foregroundColor(TvTheme.secondaryText)
        }
    }

    private func title(_ destination: CmsServiceDestination) -> String {
        switch destination {
        case .favorites: return "我的收藏"
        case .history: return "观看历史"
        case .downloads: return "离线缓存"
        case .feedback: return "意见反馈"
        case .account: return "账号"
        case .notices: return "公告"
        case .version: return "检查更新"
        }
    }

    private func loadNavigation() async {
        loading = true
        if appModel.cmsConfiguration == nil {
            await appModel.loadCmsConfiguration()
        }
        let result = try? await client.navigation()
        guard !Task.isCancelled else { return }
        navigation = result
        loading = false
    }

    private func checkVersion() async {
        guard !checkingVersion else { return }
        checkingVersion = true
        defer { checkingVersion = false }
        versionMessage = nil
        do {
            checkedVersion = try await client.version()
        } catch {
            versionMessage = "暂时无法检查更新，请重试"
        }
    }
}

@MainActor
private struct CmsFeedbackForm: View {
    let account: MemberAccount
    @State private var content = ""
    @State private var contact = ""
    @State private var sending = false
    @State private var sent = false
    @State private var message: String?
    @FocusState private var contentFocused: Bool

    var body: some View {
        TvAccountFormPage(title: "意见反馈", message: message) {
            if !sent {
                TvGlassInputField(
                    title: "反馈内容", placeholder: "10–1000 个字符",
                    text: $content, systemImage: "text.bubble"
                )
                .focused($contentFocused)
                TvGlassInputField(
                    title: "联系方式（选填）", placeholder: "最多 100 个字符",
                    text: $contact, systemImage: "envelope"
                )
                Button("提交", action: submit)
                    .buttonStyle(TvPillButtonStyle(prominent: true))
                    .disabled(sending)
            }
        }
        .onAppear { contentFocused = true }
    }

    private func submit() {
        let detail = content.trimmingCharacters(in: .whitespacesAndNewlines)
        let address = contact.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (10...1000).contains(detail.utf16.count) else {
            message = "反馈内容需为 10–1000 个字符"
            return
        }
        guard address.utf16.count <= 100 else {
            message = "联系方式最多 100 个字符"
            return
        }

        sending = true
        message = nil
        Task {
            defer { sending = false }
            do {
                try await account.sendFeedback(content: detail, contact: address.isEmpty ? nil : address)
                content = ""
                contact = ""
                sent = true
                message = "反馈已提交"
            } catch {
                message = account.phase == .guest ? "登录已失效，请重新登录" : "暂时无法提交反馈，请重试"
            }
        }
    }
}
