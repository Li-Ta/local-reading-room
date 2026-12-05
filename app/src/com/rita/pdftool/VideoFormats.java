package com.rita.pdftool;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** 文件分类与播放列表识别；实际解码由播放器根据文件内容决定。 */
final class VideoFormats {
    private static final Set<String> VIDEO = new HashSet<>(Arrays.asList(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "f4v", "wmv", "asf", "rm", "rmvb",
            "mpeg", "mpg", "mpe", "m2v", "ts", "mts", "m2ts", "vob", "3gp", "3g2", "ogv", "divx",
            "mxf", "dv", "m1v", "nsv", "ogm", "qt", "mjpeg", "mjpg"));
    private static final Set<String> PLAYLISTS = new HashSet<>(Arrays.asList(
            "m3u", "m3u8", "pls", "xspf", "asx", "mpd", "strm", "cue", "url"));
    private VideoFormats() { }
    static boolean accepts(String name, String mime) {
        String ext = extension(name);
        return !PLAYLISTS.contains(ext) && (VIDEO.contains(ext) || mime != null && mime.startsWith("video/"));
    }
    static boolean isPlaylist(String name) {
        return PLAYLISTS.contains(extension(name));
    }
    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
