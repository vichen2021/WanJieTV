// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import MarcoTVCore
import SwiftUI
#if os(tvOS)
import UIKit
#endif

struct NoticesView: View {
    let client: NoticeClient

    private enum LoadState {
        case loading
        case loaded([AppNotice])
        case failed
    }

    @State private var state: LoadState = .loading
    @State private var attempt = 0
    @State private var selectedNotice: AppNotice?
    @State private var openedNoticeID: UUID?
    @FocusState private var focusedNoticeID: UUID?

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("公告")
                .font(TvFont.sectionTitle)
                .foregroundColor(.white)
                .accessibilityAddTraits(.isHeader)

            switch state {
            case .loading:
                ProgressView("正在加载公告")
                    .font(TvFont.body)
                    .foregroundColor(TvTheme.secondaryText)
            case .loaded(let notices):
                if notices.isEmpty {
                    Text("暂无公告")
                        .font(TvFont.body)
                        .foregroundColor(TvTheme.secondaryText)
                } else {
                    ForEach(notices) { notice in
                        noticeRow(notice)
                    }
                }
            case .failed:
                Text("公告暂时无法加载")
                    .font(TvFont.body)
                    .foregroundColor(TvTheme.secondaryText)
                Button("重试") {
                    state = .loading
                    attempt += 1
                }
                .buttonStyle(TvPillButtonStyle(compact: true))
            }
        }
        .frame(maxWidth: 1080, minHeight: 520, alignment: .topLeading)
        .padding(.horizontal, 16)
        .focusSection()
        .task(id: attempt) { await load() }
        #if os(tvOS)
        .fullScreenCover(item: $selectedNotice, onDismiss: restoreRowFocus) { notice in
            NoticeDetailView(notice: notice)
        }
        #else
        .sheet(item: $selectedNotice, onDismiss: restoreRowFocus) { notice in
            NoticeDetailView(notice: notice)
                .frame(minWidth: 820, minHeight: 540)
        }
        #endif
    }

    private func noticeRow(_ notice: AppNotice) -> some View {
        Button {
            openedNoticeID = notice.id
            selectedNotice = notice
        } label: {
            HStack(spacing: 20) {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 12) {
                        Text(verbatim: notice.displayTitle)
                            .font(TvFont.button)
                            .lineLimit(2)
                        if notice.isTop {
                            Text("置顶")
                                .font(TvFont.caption)
                        }
                    }
                    if !notice.intro.isEmpty {
                        Text(verbatim: notice.intro)
                            .font(TvFont.body)
                            .lineLimit(2)
                    }
                    if let date = notice.creationDate {
                        Text(verbatim: date)
                            .font(TvFont.caption)
                    }
                }
                Spacer(minLength: 12)
                Image(systemName: "chevron.right")
                    .font(TvFont.caption)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 16)
            .frame(minHeight: 72)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .buttonStyle(TvTileButtonStyle())
        .focused($focusedNoticeID, equals: notice.id)
    }

    private func restoreRowFocus() {
        focusedNoticeID = openedNoticeID
    }

    @MainActor
    private func load() async {
        guard case .loading = state else { return }
        do {
            let notices = try await client.list()
            guard !Task.isCancelled else { return }
            state = .loaded(notices)
        } catch {
            guard !Task.isCancelled else { return }
            state = .failed
        }
    }
}

private struct NoticeDetailView: View {
    let notice: AppNotice
    @Environment(\.dismiss) private var dismiss
    @FocusState private var backFocused: Bool

    private var bodyText: String {
        if !notice.content.isEmpty { return notice.content }
        if !notice.intro.isEmpty { return notice.intro }
        return "暂无正文"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 22) {
            Button {
                dismiss()
            } label: {
                Label("返回", systemImage: "chevron.left")
            }
            .buttonStyle(TvPillButtonStyle(compact: true))
            .focused($backFocused)

            Text(verbatim: notice.displayTitle)
                .font(TvFont.pageTitle)
                .accessibilityAddTraits(.isHeader)
            if let date = notice.creationDate {
                Text(verbatim: date)
                    .font(TvFont.body)
                    .foregroundColor(TvTheme.secondaryText)
            }

            #if os(tvOS)
            NoticeReadingView(text: bodyText)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            #else
            ScrollView {
                Text(verbatim: bodyText)
                    .font(TvFont.body)
                    .lineSpacing(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            #endif
        }
        .foregroundColor(.white)
        .frame(maxWidth: 1050, maxHeight: .infinity, alignment: .topLeading)
        .padding(.horizontal, 56)
        .padding(.vertical, 42)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(TvTheme.surface.ignoresSafeArea())
        .onAppear { backFocused = true }
        .tvExitHandler { dismiss() }
    }
}

private extension AppNotice {
    var displayTitle: String { title.isEmpty ? "公告" : title }
}

#if os(tvOS)
private struct NoticeReadingView: UIViewRepresentable {
    let text: String

    func makeUIView(context: Context) -> UITextView {
        let view = ReadingTextView()
        view.isSelectable = true
        view.isUserInteractionEnabled = true
        view.isScrollEnabled = true
        view.backgroundColor = .clear
        view.textContainerInset = UIEdgeInsets(top: 16, left: 18, bottom: 16, right: 18)
        view.layer.cornerRadius = 14
        view.layer.borderWidth = 2
        view.layer.borderColor = UIColor.clear.cgColor
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        guard view.text != text else { return }
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = 10
        view.attributedText = NSAttributedString(
            string: text,
            attributes: [
                .font: UIFont.systemFont(ofSize: 25),
                .foregroundColor: UIColor.white,
                .paragraphStyle: paragraph,
            ]
        )
    }

    private final class ReadingTextView: UITextView {
        override func didUpdateFocus(in context: UIFocusUpdateContext, with coordinator: UIFocusAnimationCoordinator) {
            super.didUpdateFocus(in: context, with: coordinator)
            layer.borderColor = isFocused ? UIColor.white.cgColor : UIColor.clear.cgColor
        }
    }
}
#endif
