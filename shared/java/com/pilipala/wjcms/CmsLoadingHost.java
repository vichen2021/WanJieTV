package com.pilipala.wjcms;

import android.widget.TextView;

/** 由客户端选择是否在共享账号、片库和版本面板的等待文案旁添加本端加载图标 */
public interface CmsLoadingHost {
    void showLoading(TextView label);
}
