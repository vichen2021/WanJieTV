import UIKit

/// 星汇的等待指示器，沿用 UIKit 原有的启停与隐藏行为
final class XingHuiLoadingView: UIView {
    private static let sheet = UIImage(named: "XingHuiLoading")?.cgImage
    private static let frames: [NSValue] = (0..<80).map { index in
        // 与手机端相同，去掉边缘透明留白，坐标均相对于整张图。
        let margin: CGFloat = 1 / 12
        let rect = CGRect(x: (CGFloat(index % 8) + margin) / 8,
                          y: (CGFloat(index / 8) + margin) / 10,
                          width: (1 - 2 * margin) / 8, height: (1 - 2 * margin) / 10)
        return NSValue(cgRect: rect)
    }

    private let side: CGFloat
    private var active = false
    var hidesWhenStopped = true {
        didSet { isHidden = hidesWhenStopped && !active }
    }
    override var intrinsicContentSize: CGSize { CGSize(width: side, height: side) }

    /// 直接用原稿帧图作为图层内容，保留透明背景与原始配色
    init(size: CGFloat = 26) {
        side = size
        super.init(frame: CGRect(x: 0, y: 0, width: size, height: size))
        isUserInteractionEnabled = false
        setContentHuggingPriority(.required, for: .horizontal)
        // UIStackView 在图标隐藏时以必需约束收起宽度。
        setContentCompressionResistancePriority(UILayoutPriority(999), for: .horizontal)
        isHidden = true
        isAccessibilityElement = true
        accessibilityLabel = "正在加载"
        layer.contents = Self.sheet
        layer.contentsRect = Self.frames[0].cgRectValue
        // 应用恢复和系统偏好切换时仅重启仍在等待的控件。
        for name in [UIAccessibility.reduceMotionStatusDidChangeNotification,
                     UIApplication.didBecomeActiveNotification,
                     UIApplication.didEnterBackgroundNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(syncAnimation), name: name, object: nil)
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        syncAnimation()
    }

    /// 供列表在等待期间创建行尾指示器，替换单元格后自动停止
    static func running() -> XingHuiLoadingView {
        let indicator = XingHuiLoadingView(size: 24)
        indicator.startAnimating()
        return indicator
    }

    /// 空列表只在自己的可见范围内展示等待内容，不占用导航栏或其他操作区。
    static func listPlaceholder(_ caption: String) -> UIView {
        let container = UIView()
        container.isUserInteractionEnabled = false
        container.clipsToBounds = true
        let indicator = XingHuiLoadingView(size: 42)
        indicator.startAnimating()
        indicator.isAccessibilityElement = false
        let label = UILabel()
        label.text = caption
        label.font = MarcoTypography.cardSubtitle
        label.textColor = MarcoColors.secondaryText
        let group = UIStackView(arrangedSubviews: [indicator, label])
        group.axis = .vertical
        group.alignment = .center
        group.spacing = 6
        group.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(group)
        NSLayoutConstraint.activate([
            group.centerXAnchor.constraint(equalTo: container.centerXAnchor),
            group.centerYAnchor.constraint(equalTo: container.centerYAnchor),
            group.widthAnchor.constraint(lessThanOrEqualTo: container.widthAnchor)
        ])
        return container
    }

    /// 将等待标识放在原按钮图标位置，不移动标题和点击区域
    func replaceIcon(in button: UIButton, loading: Bool) {
        guard let icon = button.imageView else { return }
        icon.isHidden = loading
        if !loading {
            stopAnimating()
            removeFromSuperview()
            return
        }
        if superview !== button {
            translatesAutoresizingMaskIntoConstraints = false
            button.addSubview(self)
            NSLayoutConstraint.activate([
                centerXAnchor.constraint(equalTo: icon.centerXAnchor),
                centerYAnchor.constraint(equalTo: icon.centerYAnchor),
            ])
        }
        startAnimating()
    }

    /// 接口请求开始时显示，重复刷新同一状态不打断扫光
    func startAnimating() {
        active = true
        isHidden = false
        syncAnimation()
    }

    /// 结果、错误和取消共用清理逻辑
    func stopAnimating() {
        active = false
        isHidden = hidesWhenStopped
        syncAnimation()
    }

    /// 只在可见窗口内运行，减少动态效果时显示静态首帧
    @objc private func syncAnimation() {
        guard active, window != nil, UIApplication.shared.applicationState != .background,
              !UIAccessibility.isReduceMotionEnabled else {
            layer.removeAnimation(forKey: "silver")
            return
        }
        guard layer.animation(forKey: "silver") == nil else { return }
        // 离散裁切避免在相邻时间格间插值而露出其他星形。
        let sweep = CAKeyframeAnimation(keyPath: "contentsRect")
        sweep.values = Self.frames
        sweep.calculationMode = .discrete
        sweep.duration = 1.6
        sweep.repeatCount = .infinity
        layer.add(sweep, forKey: "silver")
    }
}
