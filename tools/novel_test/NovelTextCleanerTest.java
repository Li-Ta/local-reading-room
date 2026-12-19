package com.rita.pdftool;

import java.util.Arrays;
import java.util.List;

/**
 * {@link NovelTextCleaner} 纯 Java 桌面单测（零 Android 依赖）。
 */
public final class NovelTextCleanerTest {

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("FAILED: " + what);
        System.out.println("PASS " + what);
    }

    public static void main(String[] args) {
        // 1) 默认空配置零开销直通
        NovelTextCleaner.Compiled empty = NovelTextCleaner.compile("");
        check(!empty.isActive(), "空配置未激活");
        String orig = "  第一段\n\n\n\n第二段  ";
        check(orig.equals(empty.clean(orig)), "未激活时正文原样返回");

        // 2) 内置合并空行与去行首尾空白
        NovelTextCleaner.Config cfg = new NovelTextCleaner.Config(true, true, true, null);
        String norm = NovelTextCleaner.compile(cfg).clean("　　第一段   \n\n\n\n\t第二段　");
        check("第一段\n\n第二段".equals(norm), "合并多余空行并去除行首尾中英文空白");

        // 3) 文本替换 + 正则替换 + 停用规则不生效
        List<NovelTextCleaner.Rule> rules = Arrays.asList(
                new NovelTextCleaner.Rule("去广告词", "【广告】", "", false, true),
                new NovelTextCleaner.Rule("修错字", "的说", "地说", false, true),
                new NovelTextCleaner.Rule("去网址", "https?://\\S+", "", true, true),
                new NovelTextCleaner.Rule("停用规则", "保留我", "删掉", false, false)
        );
        NovelTextCleaner.Config custom = new NovelTextCleaner.Config(true, true, false, rules);
        String dirty = "他微笑的说：【广告】看 https://example.com/a 保留我\n\n\n\n下一段";
        String cleaned = NovelTextCleaner.compile(custom).clean(dirty);
        check("他微笑地说：看  保留我\n\n下一段".equals(cleaned), "文本/正则/停用规则与空行合并组合准确");

        // 4) 总开关关闭时所有规则失效
        NovelTextCleaner.Config off = custom.copy();
        off.enabled = false;
        check(!NovelTextCleaner.compile(off).isActive(), "总开关关闭时 isActive 为 false");
        check(dirty.equals(NovelTextCleaner.compile(off).clean(dirty)), "总开关关闭时原文不变");

        // 5) 序列化与反序列化往返（含特殊字符：\t \n \r \\）
        NovelTextCleaner.Config special = new NovelTextCleaner.Config(true, false, true, Arrays.asList(
                new NovelTextCleaner.Rule("特殊\t名\\称", "a\\tb\nc", "x\ry", false, true),
                new NovelTextCleaner.Rule("正则", "^=+\\s*$", "", true, false)
        ));
        String encoded = NovelTextCleaner.serialize(special);
        NovelTextCleaner.Config decoded = NovelTextCleaner.parse(encoded);
        check(decoded.enabled && !decoded.collapseBlankLines && decoded.trimLineSpaces, "头部开关往返一致");
        check(decoded.rules.size() == 2, "规则条数往返一致");
        check("特殊\t名\\称".equals(decoded.rules.get(0).name)
                        && "a\\tb\nc".equals(decoded.rules.get(0).pattern)
                        && "x\ry".equals(decoded.rules.get(0).replacement)
                        && decoded.rules.get(0).enabled && !decoded.rules.get(0).regex,
                "特殊转义字符规则往返无损");
        check("^=+\\s*$".equals(decoded.rules.get(1).pattern)
                        && decoded.rules.get(1).regex && !decoded.rules.get(1).enabled,
                "正则与停用标记往返无损");

        // 6) 正则校验与损坏正则容错
        check(NovelTextCleaner.validatePattern("", false) != null, "空模式被拒绝");
        check(NovelTextCleaner.validatePattern("[未闭合", true) != null, "非法正则被拦截");
        check(NovelTextCleaner.validatePattern("[未闭合", false) == null, "非正则模式允许方括号文本");
        NovelTextCleaner.Config badRegex = new NovelTextCleaner.Config(true, false, false,
                Arrays.asList(new NovelTextCleaner.Rule("坏正则", "[abc", "", true, true)));
        check("正文不受影响".equals(NovelTextCleaner.compile(badRegex).clean("正文不受影响")), "损坏正则安全跳过不崩");

        // 7) 内置常用模板实测
        NovelTextCleaner.Config presetCfg = new NovelTextCleaner.Config(true, true, true, NovelTextCleaner.builtinPresets());
        String webNovel = "正文第一段。\n请记住本书首发域名：www.testbook.com\n========\n正文第二段 https://a.b/c。";
        String presetOut = NovelTextCleaner.compile(presetCfg).clean(webNovel);
        check(presetOut.contains("正文第一段。") && presetOut.contains("正文第二段")
                        && !presetOut.contains("testbook") && !presetOut.contains("====") && !presetOut.contains("https://"),
                "内置常用模板成功去除网址、首发广告行与分隔线");
    }
}
