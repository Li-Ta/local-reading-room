package com.rita.pdftool;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * 把「一个图片文件夹」伪装成漫画容器（1.21.0）。
 *
 * <p>与 zip/7z/rar 的区别只有一个：条目不是压缩包内的路径，而是目录里的文件。
 * 其余（排序、页码、缩略图、长图切页）全部复用 {@link ComicEngine} 与
 * {@link ComicIndex}——它们只通过本类暴露的 count/name/open 取数据。
 *
 * <p>目录内容在**构造时**固定成快照：漫画读到一半时往目录里拖图，
 * 不会让页码在会话中途改变。下次打开重新构造，自然看到新图。
 */
final class FolderComicSource extends ComicSource {

    private final File dir;
    private final List<File> images;

    FolderComicSource(File dir) throws IOException {
        this.dir = dir;
        this.images = ImageFolder.list(dir);
        if (images.isEmpty()) throw new IOException("文件夹里没有可读图片");
    }

    @Override int count() { return images.size(); }

    @Override String name(int i) { return images.get(i).getName(); }

    @Override long length(int i) { return images.get(i).length(); }

    @Override InputStream open(int i) throws IOException {
        return buffered(new FileInputStream(images.get(i)));
    }

    @Override File directFile(int i) {
        return images.get(i);
    }

    @Override String kind() { return "folder"; }

    /** 给错误文案用：文件夹还是压缩包。 */
    static boolean isComicFolder(File f) {
        return f != null && f.isDirectory() && ImageFolder.isComicFolder(f);
    }

    @Override public void close() { }
}
