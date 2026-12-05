package com.rita.pdftool;

/**
 * <b>仅用于 PC 侧单元测试</b>的 R 桩。
 *
 * <p>生产构建里 R.java 由 aapt2 生成（`build/gen/`），不会用到这个文件。
 * 这里只是为了在普通 JVM 上单独编译 {@code Util.java} 时提供符号，
 * 让「读完自动接下一卷」的纯逻辑（{@code siblingPdf}）能脱离 Android 跑测试。
 *
 * <p>字段值全是 0 —— 测试不碰任何资源。
 */
public final class R {
    public static final class color {
        public static final int white = 0;
        public static final int primary = 0;
        public static final int page_bg = 0;
        public static final int card_bg = 0;
        public static final int dark_bg = 0;
        public static final int dark_card = 0;
        public static final int divider = 0;
        public static final int dark_divider = 0;
        public static final int sel_row_bg = 0;
        public static final int dark_sel_row_bg = 0;
        public static final int accent = 0;
        public static final int text_main = 0;
        public static final int text_sub = 0;
    }

    public static final class string {
        public static final int app_name = 0;
    }

    public static final class drawable {
        public static final int ic_doc = 0;
        public static final int press_bg = 0;
        public static final int press_dark_bg = 0;
    }

    public static final class id {
        public static final int root = 0;
    }

    public static final class layout {
        public static final int activity_main = 0;
    }
}

/**
 * 仅用于 PC 侧单元测试的 MainActivity 桩。
 *
 * <p>生产构建里 MainActivity 是完整实现。这里只需要它能提供
 * {@code REQ_STORAGE_PERM} 这个常量（{@code Util.requestScanPermission} 引用它），
 * 让测试能编译通过。测试不碰权限流程。
 */
final class MainActivity {
    public static final int REQ_STORAGE_PERM = 1002;
}
