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
    @FocusState private var focus: Control?

    private enum Control: Hashable { case username, password, retry, signOut }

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
                accountActions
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
                Task { await account.reloadProfile() }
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
