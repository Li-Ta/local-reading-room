// JNI 桥：把 UnRAR 的 C 接口包成 Java 能用的最小面（1.15.2）。
//
// 只做四件事：打开并列出条目、按索引解压到指定路径、取错误、关闭。
// 解压句柄带一个 cursor：顺序读（索引构建、连续翻页）时不必每次重开归档，
// 随机跳页才重新 open + 跳过前面的头。
#include <jni.h>
#include <android/log.h>

#include <cstdint>
#include <cstring>
#include <exception>
#include <unistd.h>
#include <sys/stat.h>
#include <string>
#include <vector>

#include "dll.hpp"

#define LOG_TAG "unrar_jni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

// 单张图片解压上限（128 MB），防止畸形压缩包撑爆设备存储
constexpr long long MAX_EXTRACT_BYTES = 128LL * 1024 * 1024;

struct Arc {
    std::string path;
    std::vector<std::u16string> names;
    std::vector<long long> sizes;
    bool encrypted = false;
    HANDLE h = nullptr;   // 解压用句柄（cursor 指向下一次 RARReadHeaderEx 将读取的条目下标）
    int cursor = 0;
};

thread_local std::string g_err;

void setErr(const std::string &s) { g_err = s; }

// 把 UnRAR 的 wchar_t 宽字符名安全转成 Java UTF-16（Android arm64 上 wchar_t 为 32 位 UTF-32）
std::u16string toUtf16(const wchar_t *wname, const char *aname) {
    std::u16string out;
    if (wname != nullptr && wname[0] != 0) {
        for (size_t i = 0; wname[i] != 0; i++) {
            uint32_t cp = static_cast<uint32_t>(wname[i]);
            if (cp <= 0xFFFF) {
                out.push_back(static_cast<char16_t>(cp));
            } else if (cp <= 0x10FFFF) {
                cp -= 0x10000;
                out.push_back(static_cast<char16_t>(0xD800 | (cp >> 10)));
                out.push_back(static_cast<char16_t>(0xDC00 | (cp & 0x3FF)));
            } else {
                out.push_back(0xFFFD);
            }
        }
        return out;
    }
    if (aname != nullptr) {
        // 兜底：按 UTF-8 解码，非法字节替换为 U+FFFD，避免直接传给 NewStringUTF 触发 ART abort
        const unsigned char *s = reinterpret_cast<const unsigned char *>(aname);
        while (*s != 0) {
            uint32_t cp = 0xFFFD;
            if (*s < 0x80) {
                cp = *s++;
            } else if ((*s & 0xE0) == 0xC0 && (s[1] & 0xC0) == 0x80) {
                cp = ((*s & 0x1F) << 6) | (s[1] & 0x3F);
                s += 2;
            } else if ((*s & 0xF0) == 0xE0 && (s[1] & 0xC0) == 0x80 && (s[2] & 0xC0) == 0x80) {
                cp = ((*s & 0x0F) << 12) | ((s[1] & 0x3F) << 6) | (s[2] & 0x3F);
                s += 3;
            } else if ((*s & 0xF8) == 0xF0 && (s[1] & 0xC0) == 0x80 && (s[2] & 0xC0) == 0x80 && (s[3] & 0xC0) == 0x80) {
                cp = ((*s & 0x07) << 18) | ((s[1] & 0x3F) << 12) | ((s[2] & 0x3F) << 6) | (s[3] & 0x3F);
                s += 4;
            } else {
                s++;
            }
            if (cp <= 0xFFFF) {
                out.push_back(static_cast<char16_t>(cp));
            } else if (cp <= 0x10FFFF) {
                cp -= 0x10000;
                out.push_back(static_cast<char16_t>(0xD800 | (cp >> 10)));
                out.push_back(static_cast<char16_t>(0xDC00 | (cp & 0x3FF)));
            } else {
                out.push_back(0xFFFD);
            }
        }
    }
    return out;
}

HANDLE openFresh(const Arc *a, unsigned int mode) {
    RAROpenArchiveDataEx d;
    memset(&d, 0, sizeof(d));
    std::vector<char> p(a->path.begin(), a->path.end());
    p.push_back('\0');
    d.ArcName = p.data();
    d.OpenMode = mode;
    HANDLE h = RAROpenArchiveEx(&d);
    if (h == nullptr) {
        setErr("open code=" + std::to_string((int) d.OpenResult));
    }
    return h;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeOpen(JNIEnv *env, jclass, jstring jpath) {
    try {
        if (jpath == nullptr) return 0;
        const char *p = env->GetStringUTFChars(jpath, nullptr);
        if (p == nullptr) return 0;
        Arc *a = new Arc();
        a->path = p;
        env->ReleaseStringUTFChars(jpath, p);

        // 用 RAR_OM_LIST 列目录：对固实 RAR 只跳头不解压，避免打开/取封面全量解压归档
        HANDLE h = openFresh(a, RAR_OM_LIST);
        if (h == nullptr) {
            delete a;
            return 0;
        }
        RARHeaderDataEx hd;
        while (true) {
            memset(&hd, 0, sizeof(hd));
            int rc = RARReadHeaderEx(h, &hd);
            if (rc != 0) {
                if (rc == ERAR_MISSING_PASSWORD) a->encrypted = true;
                break;
            }
            if ((hd.Flags & RHDF_ENCRYPTED) != 0) a->encrypted = true;
            a->names.push_back(toUtf16(hd.FileNameW, hd.FileName));
            long long sz = ((long long) hd.UnpSizeHigh << 32) | (long long) hd.UnpSize;
            a->sizes.push_back(sz);
            int pr = RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
            if (pr != 0) {
                if (pr == ERAR_MISSING_PASSWORD) a->encrypted = true;
                break;
            }
        }
        RARCloseArchive(h);
        return (jlong) (intptr_t) a;
    } catch (const std::exception &e) {
        setErr(std::string("open exception: ") + e.what());
        return 0;
    } catch (...) {
        setErr("open unknown exception");
        return 0;
    }
}

JNIEXPORT jint JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeCount(JNIEnv *, jclass, jlong ptr) {
    Arc *a = (Arc *) (intptr_t) ptr;
    return a == nullptr ? 0 : (jint) a->sizes.size();
}

JNIEXPORT jstring JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeName(JNIEnv *env, jclass, jlong ptr, jint i) {
    try {
        Arc *a = (Arc *) (intptr_t) ptr;
        if (a == nullptr || i < 0 || i >= (jint) a->names.size()) return nullptr;
        const std::u16string &s = a->names[(size_t) i];
        return env->NewString(reinterpret_cast<const jchar *>(s.data()), (jsize) s.size());
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jlong JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeSize(JNIEnv *, jclass, jlong ptr, jint i) {
    Arc *a = (Arc *) (intptr_t) ptr;
    if (a == nullptr || i < 0 || i >= (jint) a->sizes.size()) return -1;
    return (jlong) a->sizes[(size_t) i];
}

JNIEXPORT jboolean JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeEncrypted(JNIEnv *, jclass, jlong ptr) {
    Arc *a = (Arc *) (intptr_t) ptr;
    return (a != nullptr && a->encrypted) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeExtract(JNIEnv *env, jclass, jlong ptr, jint index,
                                                jstring jdest) {
    try {
        Arc *a = (Arc *) (intptr_t) ptr;
        if (a == nullptr || index < 0 || index >= (jint) a->names.size()) return -1;
        if (a->sizes[(size_t) index] > MAX_EXTRACT_BYTES) {
            setErr("entry exceeds size limit");
            return -104;
        }
        if (jdest == nullptr) return -2;
        const char *dp = env->GetStringUTFChars(jdest, nullptr);
        if (dp == nullptr) return -2;
        std::string full(dp);
        env->ReleaseStringUTFChars(jdest, dp);

        // 注意：UnRAR 的 DllDestName 是**完整目标路径**，不会拼 ExtrPath；
        // UnRAR 遇到同名文件会走替换询问；先删掉目标，避免任何交互。
        ::remove(full.c_str());

        // 若当前句柄已存在且 cursor <= index，直接从 cursor 向前推进（避免固实包 O(N^2) 重开）；
        // 只有往回跳页（index < cursor）才需要关闭并从 0 重开。
        HANDLE h = a->h;
        int cur = a->cursor;
        if (h == nullptr || cur > (int) index) {
            if (h != nullptr) {
                RARCloseArchive(h);
                a->h = nullptr;
                a->cursor = 0;
            }
            h = openFresh(a, RAR_OM_EXTRACT);
            if (h == nullptr) return -100;
            cur = 0;
        }

        RARHeaderDataEx hd;
        for (int i = cur; i <= (int) index; i++) {
            memset(&hd, 0, sizeof(hd));
            int rr = RARReadHeaderEx(h, &hd);
            if (rr != 0) {
                RARCloseArchive(h);
                a->h = nullptr;
                a->cursor = 0;
                setErr("header rc=" + std::to_string(rr));
                return -101;
            }
            if (i < (int) index) {
                int sk = RARProcessFile(h, RAR_SKIP, nullptr, nullptr);
                if (sk != 0) {
                    RARCloseArchive(h);
                    a->h = nullptr;
                    a->cursor = 0;
                    setErr("skip rc=" + std::to_string(sk));
                    return -102;
                }
            }
        }
        int rc = RARProcessFile(h, RAR_EXTRACT, nullptr, (char *) full.c_str());
        a->h = h;
        a->cursor = (int) index + 1;

        // UnRAR 会按归档里的 FileAttr 对 Unix 主机执行 chmod；某些归档带的是
        // DOS 属性（0x20），落到 Unix 上就成了 0o40 —— 属主自己都读不了。
        // 解压后统一收回 0600（实测 EACCES 的根因）。
        if (rc == 0) ::chmod(full.c_str(), 0600);
        if (rc == 0 && ::access(full.c_str(), F_OK) != 0) {
            LOGI("extract ok but file missing: %s", full.c_str());
            rc = -103;
            setErr("file missing after extract");
        }
        if (rc != 0) {
            LOGI("extract idx=%d rc=%d err=%s", (int) index, rc, g_err.c_str());
            setErr("extract rc=" + std::to_string(rc));
            if (a->h != nullptr) {
                RARCloseArchive(a->h);
                a->h = nullptr;
                a->cursor = 0;
            }
        }
        return rc;
    } catch (const std::exception &e) {
        setErr(std::string("extract exception: ") + e.what());
        return -105;
    } catch (...) {
        setErr("extract unknown exception");
        return -105;
    }
}

JNIEXPORT void JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeClose(JNIEnv *, jclass, jlong ptr) {
    try {
        Arc *a = (Arc *) (intptr_t) ptr;
        if (a == nullptr) return;
        if (a->h != nullptr) {
            RARCloseArchive(a->h);
            a->h = nullptr;
            a->cursor = 0;
        }
        delete a;
    } catch (...) {
    }
}

JNIEXPORT jstring JNICALL
Java_com_rita_pdftool_UnrarBridge_nativeError(JNIEnv *env, jclass) {
    try {
        std::u16string u16 = toUtf16(nullptr, g_err.c_str());
        return env->NewString(reinterpret_cast<const jchar *>(u16.data()), (jsize) u16.size());
    } catch (...) {
        return nullptr;
    }
}

}  // extern "C"
