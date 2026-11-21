// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import MarcoTVCore
import SwiftUI

@MainActor
struct MemberAccountView: View {
    @ObservedObject var account: MemberAccount
    @State private var registering = false
    @State private var memberName = ""
    @State private var password = ""
    @State private var nickname = ""
    @State private var validationMessage: String?
    @State private var confirmSignOut = false
    @State private var confirmSignOutEverywhere = false
    @State private var initializingGuest = false
    @State private var editor: Editor?
    @FocusState private var focus: Control?

    private enum Control: Hashable { case username, password, retry, signOut }
    private enum Editor: String, Identifiable {
        case profile, password
        var id: String { rawValue }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("账号")
                .font(TvFont.sectionTitle)
                .foregroundColor(.white)
                .accessibilityAddTraits(.isHeader)

            switch account.phase {
            case .initial, .working:
                ProgressView("请稍候")
                    .font(TvFont.body)
            case .signingOut:
                ProgressView("正在退出登录")
                    .font(TvFont.body)
            case .guest:
                accountForm
            case .signedIn:
                if let profile = account.profile {
                    profileView(profile)
                }
                MemberLibrarySummary(account: account)
                HStack(spacing: 18) {
                    Button("编辑资料") { editor = .profile }
                        .buttonStyle(TvPillButtonStyle())
                    Button("修改密码") { editor = .password }
                        .buttonStyle(TvPillButtonStyle())
                }
                accountActions
                Button("退出所有设备") { confirmSignOutEverywhere = true }
                    .buttonStyle(TvPillButtonStyle())
            case .retry:
                accountActions
            case .retrySignOut:
                Button("重试退出") {
                    Task { await account.signOut() }
                }
                .buttonStyle(TvPillButtonStyle(prominent: true))
                .focused($focus, equals: .retry)
            }
            if let message = validationMessage ?? feedbackMessage {
                Text(verbatim: message)
                    .font(TvFont.body)
                    .foregroundColor(TvTheme.secondaryText)
            }
        }
        .frame(maxWidth: 840, minHeight: 520, alignment: .topLeading)
        .padding(.horizontal, 16)
        .focusSection()
        .onChange(of: account.phase) { phase in
            switch phase {
            case .guest:
                focus = memberName.isEmpty ? .username : .password
            case .signedIn:
                memberName = ""
                nickname = ""
                registering = false
                focus = .signOut
            case .retry, .retrySignOut:
                focus = .retry
            default:
                break
            }
        }
        .confirmationDialog("退出当前账号？", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("退出登录", role: .destructive) {
                Task { await account.signOut() }
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("退出所有设备？", isPresented: $confirmSignOutEverywhere, titleVisibility: .visible) {
            Button("退出所有设备", role: .destructive) {
                Task { await account.signOutEverywhere() }
            }
            Button("取消", role: .cancel) {}
        }
        #if os(tvOS)
        .fullScreenCover(item: $editor) { action in
            editorView(action)
        }
        #else
        .sheet(item: $editor) { action in
            editorView(action)
        }
        #endif
    }

    @ViewBuilder
    private func editorView(_ action: Editor) -> some View {
        switch action {
        case .profile: MemberDetailsEditor(account: account)
        case .password: MemberPasswordEditor(account: account)
        }
    }

    private var accountForm: some View {
        VStack(alignment: .leading, spacing: 16) {
            TvGlassInputField(
                title: "用户名", placeholder: "用户名", text: $memberName, systemImage: "person"
            )
            .accessibilityLabel("用户名")
            .focused($focus, equals: .username)
            TvGlassInputField(
                title: "密码", placeholder: "密码", text: $password, systemImage: "lock", isSecure: true
            )
            .accessibilityLabel("密码")
            .focused($focus, equals: .password)
            if registering {
                TvGlassInputField(
                    title: "昵称", placeholder: "昵称（选填）", text: $nickname, systemImage: "person.text.rectangle"
                )
                .accessibilityLabel("昵称，选填")
            }
            HStack(spacing: 18) {
                Button(registering ? "注册并登录" : "登录", action: submit)
                    .buttonStyle(TvPillButtonStyle(prominent: true))
                Button(registering ? "返回登录" : "注册账号") {
                    registering.toggle()
                    password = ""
                    nickname = ""
                    validationMessage = nil
                    account.clearFeedback()
                }
                .buttonStyle(TvPillButtonStyle())
                if !registering {
                    Button("以访客身份使用", action: startGuest)
                        .buttonStyle(TvPillButtonStyle())
                        .disabled(initializingGuest)
                }
            }
        }
    }

    private func startGuest() {
        initializingGuest = true
        validationMessage = nil
        Task {
            defer { initializingGuest = false }
            do {
                try await account.initializeGuestInstallation()
                if account.phase == .guest { validationMessage = "访客模式已启用" }
            } catch {
                if account.phase == .guest { validationMessage = "暂时无法初始化访客模式，请重试" }
            }
        }
    }

    private func profileView(_ profile: MemberProfile) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if !profile.nickName.isEmpty {
                Text(verbatim: profile.nickName)
                    .font(TvFont.pageTitle)
                    .foregroundColor(.white)
            }
            profileRow("用户名", value: profile.memberName)
            if let email = profile.email, !email.isEmpty {
                profileRow("邮箱", value: email)
            }
            if let group = profile.groupName, !group.isEmpty {
                profileRow("会员组", value: group)
            }
            if let expiry = profile.endTime,
               let date = expiry.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}"#, options: .regularExpression) {
                profileRow("到期时间", value: String(expiry[date]))
            }
        }
    }

    private func profileRow(_ label: String, value: String) -> some View {
        HStack(spacing: 16) {
            Text(label).foregroundColor(TvTheme.secondaryText)
            Text(verbatim: value).foregroundColor(.white)
        }
        .font(TvFont.body)
        .accessibilityElement(children: .combine)
    }

    private var accountActions: some View {
        HStack(spacing: 18) {
            Button(account.phase == .retry ? "重试" : "刷新资料") {
                Task {
                    if account.phase == .retry {
                        await account.reloadProfile()
                    } else {
                        do {
                            _ = try await account.loadAccountProfile()
                            validationMessage = nil
                        } catch {
                            validationMessage = "暂时无法读取资料"
                        }
                    }
                }
            }
            .buttonStyle(TvPillButtonStyle(prominent: account.phase == .retry))
            .focused($focus, equals: .retry)
            Button("退出登录") { confirmSignOut = true }
                .buttonStyle(TvPillButtonStyle())
                .focused($focus, equals: .signOut)
        }
    }

    private var feedbackMessage: String? {
        switch account.feedback {
        case .credentialsRejected: return "登录失败，请检查用户名和密码"
        case .registrationRejected: return "注册失败，请检查填写的信息或更换用户名"
        case .expired: return "登录已失效，请重新登录"
        case .unavailable: return "账号服务暂时无法连接，请重试"
        case .storage: return "暂时无法更新设备上的登录状态，请重试"
        case .signOutStorage: return "未能清除本机登录状态，请重试退出"
        case .signOutUnconfirmed: return "已从此设备退出，暂未确认服务器退出"
        case nil: return nil
        }
    }

    private func submit() {
        let name = memberName.trimmingCharacters(in: .whitespacesAndNewlines)
        let displayName = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !password.isEmpty else {
            validationMessage = "请输入用户名和密码"
            return
        }
        if registering {
            guard name.range(of: #"\A[\u4e00-\u9fa5A-Za-z0-9_]{5,12}\z"#, options: .regularExpression) != nil else {
                validationMessage = "用户名需为 5–12 位汉字、字母、数字或下划线"
                return
            }
            guard password.range(of: #"\A[A-Za-z0-9_]{6,18}\z"#, options: .regularExpression) != nil else {
                validationMessage = "密码需为 6–18 位字母、数字或下划线"
                return
            }
            guard displayName.utf16.count <= 30 else {
                validationMessage = "昵称不能超过 30 个字符"
                return
            }
        }
        let submittedPassword = password
        let submittedNickname = registering ? displayName : nil
        validationMessage = nil
        password = ""
        Task {
            await account.signIn(memberName: name, password: submittedPassword, nickname: submittedNickname)
        }
    }
}

@MainActor
private struct MemberLibrarySummary: View {
    @EnvironmentObject private var appModel: AppViewModel
    @ObservedObject var account: MemberAccount
    @State private var favorites: [CmsFavorite] = []
    @State private var history: [CmsHistoryEntry] = []

    var body: some View {
        HStack(alignment: .top, spacing: 24) {
            preview("我的收藏", favorites.map {
                PreviewEntry(name: $0.vodName ?? "未命名内容", identity: $0.identity, id: $0.id,
                             subtitle: $0.favoriteTime.map { String($0.prefix(10)) }, progress: nil)
            }, showsFavorites: true)
            preview("观看历史", history.map {
                PreviewEntry(name: $0.vodName ?? "未命名内容", identity: $0.identity, id: $0.id,
                             subtitle: $0.fj, progress: $0.progress)
            }, showsFavorites: false)
        }
        .task(id: account.profile?.id) {
            favorites = []
            history = []
            guard let owner = account.profile?.id else { return }
            if let page = try? await account.favoritePage(limit: 2),
               !Task.isCancelled, account.profile?.id == owner {
                favorites = page.items
            }
            if let page = try? await account.historyPage(limit: 2),
               !Task.isCancelled, account.profile?.id == owner {
                history = page.items
            }
        }
    }

    private func preview(
        _ title: String, _ entries: [PreviewEntry], showsFavorites: Bool
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(title) {
                appModel.libraryShowsFavorites = showsFavorites
                appModel.selectedTab = .library
            }
            .buttonStyle(TvPillButtonStyle(compact: true))
            ForEach(entries) { entry in
                if let identity = entry.identity {
                    Button { appModel.openLibraryItem(identity, title: entry.name) } label: {
                        previewContent(entry)
                    }
                    .buttonStyle(TvPillButtonStyle(compact: true))
                } else {
                    previewContent(entry)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func previewContent(_ entry: PreviewEntry) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(verbatim: entry.name).font(TvFont.body).lineLimit(1)
            if let subtitle = entry.subtitle, !subtitle.isEmpty {
                Text(verbatim: subtitle).font(TvFont.caption).lineLimit(1)
            }
            if let progress = entry.progress {
                ProgressView(value: progress).accessibilityLabel("观看进度")
            }
        }
    }

    private struct PreviewEntry: Identifiable {
        let name: String
        let identity: CmsLibraryIdentity?
        let id: UUID
        let subtitle: String?
        let progress: Double?
    }
}

@MainActor
private struct MemberDetailsEditor: View {
    let account: MemberAccount
    @Environment(\.dismiss) private var dismiss
    @State private var nickname = ""
    @State private var email = ""
    @State private var portrait = ""
    @State private var originalPortrait: String?
    @State private var loaded = false
    @State private var working = false
    @State private var message: String?
    @FocusState private var nicknameFocused: Bool

    var body: some View {
        TvAccountFormPage(title: "编辑资料", message: message) {
            if loaded {
                TvGlassInputField(title: "昵称", placeholder: "昵称", text: $nickname, systemImage: "person")
                    .focused($nicknameFocused)
                TvGlassInputField(title: "邮箱", placeholder: "邮箱", text: $email, systemImage: "envelope")
                TvGlassInputField(title: "头像网址", placeholder: "头像网址（选填）", text: $portrait, systemImage: "photo")
                Button("保存", action: save)
                    .buttonStyle(TvPillButtonStyle(prominent: true))
                    .disabled(working)
            } else if working || message == nil {
                ProgressView("正在读取资料")
            } else {
                Button("重试") { Task { await load() } }
                    .buttonStyle(TvPillButtonStyle(prominent: true))
            }
        }
        .task { await load() }
    }

    private func load() async {
        guard !working else { return }
        working = true
        defer { working = false }
        do {
            let details = try await account.loadAccountProfile()
            nickname = details.nickName
            email = details.email ?? ""
            portrait = details.portrait ?? ""
            originalPortrait = details.portrait
            message = nil
            loaded = true
            nicknameFocused = true
        } catch {
            message = account.phase == .guest ? "登录已失效，请重新登录" : "暂时无法读取资料"
        }
    }

    private func save() {
        let nick = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let mail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let image = portrait.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...30).contains(nick.utf16.count) else {
            message = "昵称需为 1–30 个字符"
            return
        }
        let address = mail.split(separator: "@", omittingEmptySubsequences: false)
        guard mail.isEmpty || (address.count == 2 && address.allSatisfy { !$0.isEmpty } &&
            mail.rangeOfCharacter(from: .whitespacesAndNewlines) == nil) else {
            message = "请输入有效的邮箱"
            return
        }
        let changedImage = image == (originalPortrait ?? "") ? nil : image
        if let changedImage, !changedImage.isEmpty {
            guard changedImage.utf16.count <= 500,
                  let components = URLComponents(string: changedImage), components.scheme?.lowercased() == "https",
                  let host = components.host, !host.isEmpty,
                  components.user == nil, components.password == nil else {
                message = "请输入有效的 HTTPS 头像网址"
                return
            }
        }
        working = true
        message = nil
        Task {
            defer { working = false }
            do {
                try await account.updateAccountProfile(
                    MemberProfileUpdate(nickName: nick, portrait: changedImage, email: mail.isEmpty ? nil : mail)
                )
                dismiss()
            } catch {
                message = account.phase == .guest ? "登录已失效，请重新登录" : "资料暂时无法保存"
            }
        }
    }
}

@MainActor
private struct MemberPasswordEditor: View {
    let account: MemberAccount
    @State private var old = ""
    @State private var replacement = ""
    @State private var confirmation = ""
    @State private var working = false
    @State private var changed = false
    @State private var message: String?
    @FocusState private var oldFocused: Bool

    var body: some View {
        TvAccountFormPage(title: "修改密码", message: message) {
            if !changed {
                TvGlassInputField(title: "原密码", placeholder: "原密码", text: $old, systemImage: "lock", isSecure: true)
                    .focused($oldFocused)
                TvGlassInputField(title: "新密码", placeholder: "6–18 位字母、数字或下划线", text: $replacement, systemImage: "lock", isSecure: true)
                TvGlassInputField(title: "确认新密码", placeholder: "确认新密码", text: $confirmation, systemImage: "lock", isSecure: true)
                Button("确认修改", action: save)
                    .buttonStyle(TvPillButtonStyle(prominent: true))
                    .disabled(working)
            }
        }
        .onAppear { oldFocused = true }
    }

    private func save() {
        guard !old.isEmpty else { message = "请输入原密码"; return }
        guard replacement.range(of: #"\A[A-Za-z0-9_]{6,18}\z"#, options: .regularExpression) != nil else {
            message = "新密码需为 6–18 位字母、数字或下划线"
            return
        }
        guard replacement == confirmation else { message = "两次输入的新密码不一致"; return }
        let oldPassword = old
        let newPassword = replacement
        old = ""
        replacement = ""
        confirmation = ""
        message = nil
        working = true
        Task {
            defer { working = false }
            do {
                try await account.changePassword(old: oldPassword, new: newPassword, confirmation: newPassword)
                changed = true
                message = "密码已修改"
            } catch MemberAccountError.rejected {
                message = "未能修改密码，请检查原密码和新密码"
            } catch {
                message = account.phase == .guest ? "登录已失效，请重新登录" : "暂时无法修改密码"
            }
        }
    }
}

@MainActor
struct TvAccountFormPage<Content: View>: View {
    let title: String
    let message: String?
    @ViewBuilder let content: () -> Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Button("返回") { dismiss() }
                    .buttonStyle(TvPillButtonStyle(compact: true))
                Text(title).font(TvFont.pageTitle).accessibilityAddTraits(.isHeader)
                content()
                if let message {
                    Text(verbatim: message).font(TvFont.body).foregroundColor(TvTheme.secondaryText)
                }
            }
            .frame(maxWidth: 860, alignment: .leading)
            .padding(40)
            .focusSection()
        }
        .background(TvTheme.surface.ignoresSafeArea())
        .tvExitHandler { dismiss() }
    }
}
