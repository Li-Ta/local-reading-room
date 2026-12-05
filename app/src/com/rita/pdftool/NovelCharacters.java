package com.rita.pdftool;

/** Boundaries shared by TXT chunking and line wrapping. See Unicode UAX #29. */
final class NovelCharacters {
    private NovelCharacters() { }

    static int next(String text, int start) {
        int cp = text.codePointAt(start);
        int end = start + Character.charCount(cp);
        if (regional(cp) && end < text.length() && regional(text.codePointAt(end))) end += 2;
        while (end < text.length()) {
            int next = text.codePointAt(end);
            int type = Character.getType(next);
            if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK || next == 0x200c
                    || (next >= 0x1f3fb && next <= 0x1f3ff)
                    || (next >= 0xe0020 && next <= 0xe007f)) {
                end += Character.charCount(next);
            } else if (next == 0x200d) {
                end++;
                if (end < text.length() && text.charAt(end) != '\n') end += Character.charCount(text.codePointAt(end));
            } else break;
        }
        return end;
    }

    private static boolean regional(int code) { return code >= 0x1f1e6 && code <= 0x1f1ff; }

    static int boundary(String text, int start, int limit) {
        int end = start;
        while (end < limit) {
            int next = next(text, end);
            if (next > limit) break;
            end = next;
        }
        return end;
    }
}
