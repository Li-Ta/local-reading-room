package com.rita.pdftool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * TXT 小说正文净化引擎（纯 Java，零 Android 依赖，PC 侧可直接单测）。
 *
 * <p>只读净化展示与搜索文本，绝不修改磁盘原文件。空配置或关闭时 {@link Compiled#isActive()}
 * 返回 false，正文零拷贝直通。
 */
final class NovelTextCleaner {

    static final int MAX_RULES = 50;
    static final int MAX_FIELD_LEN = 256;
    private static final String HEADER = "NTC1";

    private NovelTextCleaner() { }

    static final class Rule {
        final String name;
        final String pattern;
        final String replacement;
        final boolean regex;
        final boolean enabled;

        Rule(String name, String pattern, String replacement, boolean regex, boolean enabled) {
            this.name = clamp(name == null ? "" : name.trim(), 64);
            this.pattern = clamp(pattern == null ? "" : pattern, MAX_FIELD_LEN);
            this.replacement = clamp(replacement == null ? "" : replacement, MAX_FIELD_LEN);
            this.regex = regex;
            this.enabled = enabled;
        }

        Rule withEnabled(boolean next) {
            return new Rule(name, pattern, replacement, regex, next);
        }

        String displayName() {
            if (!name.isEmpty()) return name;
            return pattern.length() > 24 ? pattern.substring(0, 24) + "…" : pattern;
        }
    }

    static final class Config {
        boolean enabled;
        boolean collapseBlankLines;
        boolean trimLineSpaces;
        final List<Rule> rules;

        Config() {
            this(true, false, false, new ArrayList<>());
        }

        Config(boolean enabled, boolean collapseBlankLines, boolean trimLineSpaces, List<Rule> rules) {
            this.enabled = enabled;
            this.collapseBlankLines = collapseBlankLines;
            this.trimLineSpaces = trimLineSpaces;
            this.rules = new ArrayList<>();
            if (rules != null) {
                for (Rule r : rules) {
                    if (r != null && !r.pattern.isEmpty() && this.rules.size() < MAX_RULES) {
                        this.rules.add(r);
                    }
                }
            }
        }

        Config copy() {
            return new Config(enabled, collapseBlankLines, trimLineSpaces, new ArrayList<>(rules));
        }

        int enabledRuleCount() {
            int n = 0;
            for (Rule r : rules) if (r.enabled && !r.pattern.isEmpty()) n++;
            return n;
        }
    }

    static final class Compiled {
        private static final Pattern BLANK_LINES = Pattern.compile("\n{3,}");
        private static final Pattern LINE_EDGE_SPACES = Pattern.compile("(?m)^[ \\t\\u3000]+|[ \\t\\u3000]+$");

        private final boolean active;
        private final boolean collapseBlankLines;
        private final boolean trimLineSpaces;
        private final List<CompiledRule> compiledRules;

        private static final class CompiledRule {
            final Pattern regex;
            final String literal;
            final String replacement;

            CompiledRule(Pattern regex, String literal, String replacement) {
                this.regex = regex;
                this.literal = literal;
                this.replacement = replacement;
            }
        }

        Compiled(Config cfg) {
            if (cfg == null || !cfg.enabled) {
                this.active = false;
                this.collapseBlankLines = false;
                this.trimLineSpaces = false;
                this.compiledRules = Collections.emptyList();
                return;
            }
            List<CompiledRule> list = new ArrayList<>();
            for (Rule r : cfg.rules) {
                if (r == null || !r.enabled || r.pattern.isEmpty()) continue;
                if (r.regex) {
                    try {
                        Pattern p = Pattern.compile(r.pattern, Pattern.MULTILINE);
                        list.add(new CompiledRule(p, null, r.replacement));
                    } catch (PatternSyntaxException ignored) {
                        // 忽略历史或手工编辑损坏的非法正则，避免拖垮整章阅读
                    }
                } else {
                    list.add(new CompiledRule(null, r.pattern, r.replacement));
                }
            }
            this.collapseBlankLines = cfg.collapseBlankLines;
            this.trimLineSpaces = cfg.trimLineSpaces;
            this.compiledRules = list;
            this.active = collapseBlankLines || trimLineSpaces || !list.isEmpty();
        }

        boolean isActive() {
            return active;
        }

        String clean(String text) {
            if (!active || text == null || text.isEmpty()) return text == null ? "" : text;
            String out = text;
            for (CompiledRule cr : compiledRules) {
                if (cr.regex != null) {
                    try {
                        out = cr.regex.matcher(out).replaceAll(Matcher.quoteReplacement(cr.replacement));
                    } catch (RuntimeException ignored) { }
                } else {
                    out = out.replace(cr.literal, cr.replacement);
                }
            }
            if (trimLineSpaces) {
                out = LINE_EDGE_SPACES.matcher(out).replaceAll("");
            }
            if (collapseBlankLines) {
                out = BLANK_LINES.matcher(out).replaceAll("\n\n");
            }
            return out;
        }
    }

    /** 校验正则语法；合法返回 null，非法返回可读错误提示。 */
    static String validatePattern(String pattern, boolean regex) {
        if (pattern == null || pattern.isEmpty()) return "匹配内容不能为空";
        if (pattern.length() > MAX_FIELD_LEN) return "匹配内容不能超过 " + MAX_FIELD_LEN + " 个字符";
        if (!regex) return null;
        try {
            Pattern.compile(pattern, Pattern.MULTILINE);
            return null;
        } catch (PatternSyntaxException e) {
            return "正则表达式有误：" + e.getDescription();
        }
    }

    /** 内置常用去广告/水印预设，供用户一键添加。 */
    static List<Rule> builtinPresets() {
        List<Rule> list = new ArrayList<>();
        list.add(new Rule("去除常见网址水印",
                "https?://[^\\s\\u4e00-\\u9fa5]+|www\\.[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(?:/[^\\s\\u4e00-\\u9fa5]*)?",
                "", true, true));
        list.add(new Rule("去除求收藏/推荐/首发提示行",
                "^.*(?:请记住本书首发域名|手机版阅读网址|求收藏|求推荐票|求月票|本书首发|未完待续，请继续阅读).*$",
                "", true, true));
        list.add(new Rule("去除符号分隔线",
                "^[\\s\\u3000]*[=*~_\\-—#★☆◆◇]{6,}[\\s\\u3000]*$",
                "", true, true));
        return list;
    }

    static Compiled compile(Config cfg) {
        return new Compiled(cfg);
    }

    static Compiled compile(String serialized) {
        return new Compiled(parse(serialized));
    }

    /** 纯文本转义序列化（零第三方/Android 依赖，可直接随 Prefs 与备份导出导入）。 */
    static String serialize(Config cfg) {
        if (cfg == null) return "";
        if (!cfg.collapseBlankLines && !cfg.trimLineSpaces && cfg.rules.isEmpty() && cfg.enabled) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(HEADER)
                .append('|').append(cfg.enabled ? '1' : '0')
                .append('|').append(cfg.collapseBlankLines ? '1' : '0')
                .append('|').append(cfg.trimLineSpaces ? '1' : '0');
        int count = 0;
        for (Rule r : cfg.rules) {
            if (r == null || r.pattern.isEmpty() || count >= MAX_RULES) continue;
            count++;
            sb.append('\n')
                    .append(r.enabled ? '1' : '0').append('\t')
                    .append(r.regex ? '1' : '0').append('\t')
                    .append(escape(r.name)).append('\t')
                    .append(escape(r.pattern)).append('\t')
                    .append(escape(r.replacement));
        }
        return sb.toString();
    }

    static Config parse(String raw) {
        if (raw == null || raw.isEmpty()) return new Config();
        String[] lines = raw.split("\n", -1);
        if (lines.length == 0 || !lines[0].startsWith(HEADER + "|")) return new Config();
        String[] head = lines[0].split("\\|", -1);
        boolean enabled = head.length > 1 && "1".equals(head[1]);
        boolean collapse = head.length > 2 && "1".equals(head[2]);
        boolean trim = head.length > 3 && "1".equals(head[3]);
        List<Rule> rules = new ArrayList<>();
        for (int i = 1; i < lines.length && rules.size() < MAX_RULES; i++) {
            if (lines[i].isEmpty()) continue;
            String[] cols = lines[i].split("\t", -1);
            if (cols.length < 5) continue;
            boolean rEnabled = "1".equals(cols[0]);
            boolean rRegex = "1".equals(cols[1]);
            String name = unescape(cols[2]);
            String pattern = unescape(cols[3]);
            String repl = unescape(cols[4]);
            if (!pattern.isEmpty()) {
                rules.add(new Rule(name, pattern, repl, rRegex, rEnabled));
            }
        }
        return new Config(enabled, collapse, trim, rules);
    }

    private static String escape(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\t') sb.append("\\t");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String clamp(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
