import com.rita.pdftool.ImageFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/**
 * 图片文件夹的枚举与判定（1.21.0）。
 *
 * <p>锁三件事：
 * <ol>
 *   <li>只收直接子文件里的图片，且按自然序排（1, 2, 10 而不是 1, 10, 2）；</li>
 *   <li>隐藏文件 / Thumbs.db / 非图片不进来；</li>
 *   <li>{@code isComicFolder} 的四个否决条件：张数不足、.nomedia、系统媒体目录、非目录。</li>
 * </ol>
 *
 * <p>图片本身用空文件代替——这里测的是「枚举与排序」，解码另有 ComicIndex 的测试。
 */
public class ImageFolderTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("imgfolder").toFile();
        try {
            testListAndSort(root);
            testJunkFiltered(root);
            testBytes(root);
            testThreshold(root);
            testNomedia(root);
            testSystemDir(root);
            testCover(root);
        } finally {
            delete(root);
        }

        System.out.println();
        System.out.println("通过 " + passed + " / " + (passed + failed));
        if (failed > 0) {
            System.out.println("❌ 有 " + failed + " 个用例失败");
            System.exit(1);
        }
        System.out.println("✓ 全部通过");
    }

    static void testListAndSort(File root) throws IOException {
        File d = mkdir(root, "sort");
        touch(d, "10.png");
        touch(d, "2.JPG");
        touch(d, "1.jpeg");
        String[] names = names(ImageFolder.list(d));
        check("自然序 1 → 2 → 10", "1.jpeg,2.JPG,10.png".equals(String.join(",", names)));
        check("count = 3", ImageFolder.list(d).size() == 3);
    }

    static void testJunkFiltered(File root) throws IOException {
        File d = mkdir(root, "junk");
        touch(d, "01.png");
        touch(d, ".hidden.jpg");
        touch(d, "Thumbs.db");
        touch(d, "desktop.ini");
        touch(d, "readme.txt");
        mkdir(d, "sub");                       // 子目录不算条目
        check("垃圾被过滤，只剩 1 张", ImageFolder.list(d).size() == 1);
    }

    static void testBytes(File root) throws IOException {
        File dir = mkdir(root, "bytes");
        Files.write(new File(dir, "1.jpg").toPath(), new byte[100]);
        Files.write(new File(dir, "2.png").toPath(), new byte[48]);
        Files.write(new File(dir, ".hidden.jpg").toPath(), new byte[20]);
        Files.write(new File(dir, "readme.txt").toPath(), new byte[32]);
        Files.write(new File(mkdir(dir, "sub"), "3.png").toPath(), new byte[512]);
        check("漫画大小只汇总本卷图片", ImageFolder.totalBytes(dir) == 148);
        check("不存在的目录大小未知", ImageFolder.totalBytes(new File(dir, "missing")) == -1);
    }

    static void testThreshold(File root) throws IOException {
        File four = mkdir(root, "four");
        for (int i = 1; i <= 4; i++) touch(four, i + ".png");
        check("4 张不够 5 张 → 不算漫画", !ImageFolder.isComicFolder(four));

        File five = mkdir(root, "five");
        for (int i = 1; i <= 5; i++) touch(five, i + ".png");
        check("5 张 → 算漫画", ImageFolder.isComicFolder(five));
        check("普通文件不算", !ImageFolder.isComicFolder(new File(five, "1.png")));
    }

    static void testNomedia(File root) throws IOException {
        File d = mkdir(root, "nomedia");
        for (int i = 1; i <= 6; i++) touch(d, i + ".png");
        touch(d, ".nomedia");
        check(".nomedia 目录不算漫画", !ImageFolder.isComicFolder(d));
    }

    static void testSystemDir(File root) throws IOException {
        File dcim = mkdir(root, "DCIM");
        for (int i = 1; i <= 6; i++) touch(dcim, i + ".jpg");
        check("DCIM 不算漫画", !ImageFolder.isComicFolder(dcim));
    }

    static void testCover(File root) throws IOException {
        File d = mkdir(root, "cover");
        touch(d, "b.png");
        touch(d, "a.png");
        String cover = ImageFolder.coverOf(d);
        check("封面取自然序第一张", cover != null && cover.endsWith("a.png"));
        check("空目录没有封面", ImageFolder.coverOf(mkdir(root, "empty")) == null);
    }

    static File mkdir(File parent, String name) {
        File d = new File(parent, name);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    static void touch(File dir, String name) throws IOException {
        new File(dir, name).createNewFile();
    }

    static String[] names(java.util.List<File> files) {
        String[] out = new String[files.size()];
        for (int i = 0; i < out.length; i++) out[i] = files.get(i).getName();
        return out;
    }

    static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) delete(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  ✓ " + name); }
        else { failed++; System.out.println("  ✗ " + name); }
    }
}
