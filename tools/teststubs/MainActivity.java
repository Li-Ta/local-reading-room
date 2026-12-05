package com.rita.pdftool;

/**
 * <b>仅用于 PC 侧测试</b>的 MainActivity 桩。
 *
 * <p>为什么需要它：{@code Util.requestScanPermission} 里引用了
 * {@code MainActivity.REQ_STORAGE_PERM} 这个常量。PC 侧测试只编译
 * {@code Util.java} 一个生产文件，不像整包构建那样会编到真的 MainActivity，
 * 于是会报「找不到符号」。
 *
 * <p>生产构建里这个文件<b>不会</b>被编译 —— build.sh 的 javac 只扫
 * {@code src/} 与 {@code build/gen/}（见 build.sh 的 SRCS），
 * {@code tools/} 整个目录不在里面。三套测试的 run.sh 各自显式把它列进
 * javac 参数，所以只有测试链路会看到它。
 *
 * <p>数值必须与生产一致（{@code MainActivity.REQ_STORAGE_PERM = 1002}），
 * 但要紧的是类型对得上，值本身测试不校验。真要改了生产那边，这里跟着改。
 */
final class MainActivity {
    static final int REQ_STORAGE_PERM = 1002;
}
