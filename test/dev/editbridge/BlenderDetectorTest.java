package dev.editbridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * BlenderDetector 的独立测试：不需要 IDE、不需要真的装 Blender、不碰真实 /Applications。
 * 所有假 .app 都造在系统临时目录里，跑完自动删掉。
 *
 * 覆盖任务要求的 7 项：
 * 1. 没有安装
 * 2. 已安装（版本可读）
 * 3. 自定义路径
 * 4. 可执行文件不存在
 * 5. 版本无法读取
 * 6. 检测路径无权限
 * 7. 原有功能不受影响 —— 这条要在插件跑起来后用 curl 验，见汇报
 *
 * 额外补了架构识别（arm64 / x86_64 / universal）和"坏候选不压过好候选"。
 */
public final class BlenderDetectorTest {

    private static int pass = 0;
    private static int fail = 0;
    private static Path root;

    public static void main(String[] args) throws Exception {
        root = Files.createTempDirectory("eb_blender_test");
        System.out.println("临时目录：" + root);
        System.out.println();
        try {
            caseNotFound();
            caseInstalled();
            caseCustomPath();
            caseMissingExecutable();
            caseNoVersion();
            caseNoPermission();
            casePathLookup();
            caseArchX86();
            caseArchUniversal();
            casePreferGoodOverBroken();
            caseJsonShape();
        } finally {
            deleteTree(root);
            System.out.println();
            System.out.println("已清理临时目录");
        }
        System.out.println();
        System.out.println("=== 通过 " + pass + " 项，失败 " + fail + " 项 ===");
        if (fail > 0) {
            System.exit(1);
        }
    }

    /** 场景 1：机器上完全没有 Blender */
    private static void caseNotFound() {
        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(), List.of(), false);
        check("1 未安装 → NOT_FOUND", r.status == BlenderDetector.Status.NOT_FOUND, "实际 " + r.status);
        check("1 未安装 → installed=false", !r.installed, "installed=" + r.installed);
        check("1 未安装 → version=null", r.version == null, "version=" + r.version);
        check("1 未安装 → 没有 error（未安装不是错误）", r.error == null, "error=" + r.error);
    }

    /** 场景 2：正常安装，版本可从 Info.plist 读到 */
    private static void caseInstalled() throws IOException {
        Path app = makeApp("Blender.app", "4.2.0", thinArm64());
        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(app), List.of(), false);
        check("2 已安装 → READY", r.status == BlenderDetector.Status.READY, "实际 " + r.status);
        check("2 已安装 → installed=true", r.installed, "installed=" + r.installed);
        check("2 已安装 → 版本 4.2.0", "4.2.0".equals(r.version), "version=" + r.version);
        check("2 已安装 → 架构 arm64", "arm64".equals(r.architecture), "arch=" + r.architecture);
        check("2 已安装 → 可执行路径以 /Blender 结尾",
                r.executablePath != null && r.executablePath.endsWith("/Blender"),
                "path=" + r.executablePath);
    }

    /** 场景 3：装在非默认位置，靠 ?path= 显式指定 */
    private static void caseCustomPath() throws IOException {
        Path custom = root.resolve("opt").resolve("MyBlender").resolve("Blender.app");
        Files.createDirectories(custom.resolve("Contents").resolve("MacOS"));
        Files.write(custom.resolve("Contents").resolve("MacOS").resolve("Blender"), thinArm64());
        writePlist(custom.resolve("Contents").resolve("Info.plist"), "4.5.1");

        BlenderDetector.Result r = BlenderDetector.detect(custom.toString(), List.of(), List.of(), false);
        check("3 自定义路径 → READY", r.status == BlenderDetector.Status.READY, "实际 " + r.status);
        check("3 自定义路径 → 版本 4.5.1", "4.5.1".equals(r.version), "version=" + r.version);
        check("3 自定义路径 → source=custom", "custom".equals(r.source), "source=" + r.source);
    }

    /** 场景 4：.app 在，但里面没有可执行文件 */
    private static void caseMissingExecutable() throws IOException {
        Path broken = root.resolve("Broken.app");
        Files.createDirectories(broken.resolve("Contents"));
        writePlist(broken.resolve("Contents").resolve("Info.plist"), "4.0.0");

        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(broken), List.of(), false);
        check("4 缺可执行 → ERROR", r.status == BlenderDetector.Status.ERROR, "实际 " + r.status);
        check("4 缺可执行 → installed=true（确实找到了 app）", r.installed, "installed=" + r.installed);
        check("4 缺可执行 → error 说明原因",
                r.error != null && r.error.contains("没有可执行文件"), "error=" + r.error);
        check("4 缺可执行 → executablePath=null", r.executablePath == null, "path=" + r.executablePath);
    }

    /** 场景 5：有可执行文件，但 Info.plist 缺失 → 版本读不出 */
    private static void caseNoVersion() throws IOException {
        Path app = makeApp("NoVer.app", null, thinArm64());
        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(app), List.of(), false);
        check("5 版本读不出 → FOUND", r.status == BlenderDetector.Status.FOUND, "实际 " + r.status);
        check("5 版本读不出 → version=null（不编造）", r.version == null, "version=" + r.version);
        check("5 版本读不出 → error 提示原因", r.error != null, "error=" + r.error);
    }

    /** 场景 6：候选目录没有读权限 → 跳过，不能崩 */
    private static void caseNoPermission() throws IOException {
        Path locked = root.resolve("Locked");
        Files.createDirectories(locked.resolve("Blender.app").resolve("Contents").resolve("MacOS"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        try {
            BlenderDetector.Result r = BlenderDetector.detect(null,
                    List.of(locked.resolve("Blender.app")), List.of(), false);
            check("6 无权限 → 不抛异常，有结果", r != null, "返回 null");
            check("6 无权限 → NOT_FOUND 或 ERROR（不冒充 READY）",
                    r.status == BlenderDetector.Status.NOT_FOUND || r.status == BlenderDetector.Status.ERROR,
                    "实际 " + r.status);
        } catch (Throwable t) {
            check("6 无权限 → 不抛异常", false, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** 场景 7（补充）：PATH 里有 blender 命令，真实情况是指向 .app 的符号链接 */
    private static void casePathLookup() throws IOException {
        Path app = makeApp("PathApp.app", "4.3.0", thinArm64());
        Path bin = root.resolve("bin");
        Files.createDirectories(bin);
        Path link = bin.resolve("blender");
        Files.createSymbolicLink(link, app.resolve("Contents").resolve("MacOS").resolve("Blender"));

        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(), List.of(bin), false);
        check("7 PATH 命令 → READY", r.status == BlenderDetector.Status.READY, "实际 " + r.status);
        check("7 PATH 命令 → 顺着链接读到版本 4.3.0", "4.3.0".equals(r.version), "version=" + r.version);
        check("7 PATH 命令 → source=path", "path".equals(r.source), "source=" + r.source);
        check("7 PATH 命令 → 路径是解析后的真身",
                r.executablePath != null && r.executablePath.contains("PathApp.app"),
                "path=" + r.executablePath);
    }

    /** 补充：x86_64 二进制要认成 x86_64（Rosetta 跑的旧版） */
    private static void caseArchX86() throws IOException {
        Path app = makeApp("X86.app", "3.6.0", thinX86());
        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(app), List.of(), false);
        check("补充 x86_64 架构识别", "x86_64".equals(r.architecture), "arch=" + r.architecture);
    }

    /** 补充：多架构二进制要认成 universal */
    private static void caseArchUniversal() throws IOException {
        Path app = makeApp("Uni.app", "4.1.0", fatUniversal());
        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(app), List.of(), false);
        check("补充 universal 架构识别", "universal".equals(r.architecture), "arch=" + r.architecture);
    }

    /** 补充：坏 .app 不能压过 PATH 里能用的 blender */
    private static void casePreferGoodOverBroken() throws IOException {
        Path broken = root.resolve("Broken2.app");
        Files.createDirectories(broken.resolve("Contents"));
        writePlist(broken.resolve("Contents").resolve("Info.plist"), "4.0.0");

        Path good = makeApp("Good2.app", "4.4.0", thinArm64());
        Path bin = root.resolve("bin2");
        Files.createDirectories(bin);
        Files.createSymbolicLink(bin.resolve("blender"),
                good.resolve("Contents").resolve("MacOS").resolve("Blender"));

        BlenderDetector.Result r = BlenderDetector.detect(null, List.of(broken), List.of(bin), false);
        check("补充 坏的 app 不压过好的命令 → READY",
                r.status == BlenderDetector.Status.READY, "实际 " + r.status);
        check("补充 取的是 PATH 那条", "path".equals(r.source), "source=" + r.source);
        check("补充 版本来自好的那个 4.4.0", "4.4.0".equals(r.version), "version=" + r.version);
    }

    /** 补充：JSON 字段齐全，且是合法结构 */
    private static void caseJsonShape() {
        String json = BlenderDetector.json("");
        String[] fields = {"\"ok\":true", "\"installed\":", "\"running\":", "\"version\":",
                "\"executablePath\":", "\"architecture\":", "\"status\":", "\"error\":", "\"note\":"};
        boolean all = true;
        StringBuilder missing = new StringBuilder();
        for (String f : fields) {
            if (!json.contains(f)) {
                all = false;
                missing.append(f).append(' ');
            }
        }
        check("补充 JSON 含全部必需字段", all, "缺少 " + missing);
        check("补充 JSON 没有 CONNECTED 字样", !json.contains("CONNECTED"), json);
    }

    // ---------- 造数据 ----------

    private static Path makeApp(String name, String version, byte[] machO) throws IOException {
        Path app = root.resolve(name);
        Path macos = app.resolve("Contents").resolve("MacOS");
        Files.createDirectories(macos);
        Path exe = macos.resolve("Blender");
        Files.write(exe, machO);
        exe.toFile().setExecutable(true);
        if (version != null) {
            writePlist(app.resolve("Contents").resolve("Info.plist"), version);
        }
        return app;
    }

    private static void writePlist(Path plist, String version) throws IOException {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                + "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "  <key>CFBundleName</key>\n  <string>Blender</string>\n"
                + "  <key>CFBundleShortVersionString</key>\n  <string>" + version + "</string>\n"
                + "</dict>\n</plist>\n";
        Files.write(plist, xml.getBytes(StandardCharsets.UTF_8));
    }

    /** 64 位单架构 arm64：magic 0xFEEDFACF 小端 + cputype 0x0100000C 小端 */
    private static byte[] thinArm64() {
        return new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE,
                0x0C, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00};
    }

    /** 64 位单架构 x86_64：cputype 0x01000007 小端 */
    private static byte[] thinX86() {
        return new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE,
                0x07, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00};
    }

    /** 多架构：magic 0xCAFEBABE 大端 + nfat_arch=2 + 两条 arm64 / x86_64 记录 */
    private static byte[] fatUniversal() {
        byte[] b = new byte[8 + 20 * 2];
        b[0] = (byte) 0xCA;
        b[1] = (byte) 0xFE;
        b[2] = (byte) 0xBA;
        b[3] = (byte) 0xBE;
        b[4] = 0x00;
        b[5] = 0x00;
        b[6] = 0x00;
        b[7] = 0x02;
        // 第一条：cputype 0x0100000C
        b[8] = 0x01;
        b[9] = 0x00;
        b[10] = 0x00;
        b[11] = 0x0C;
        // 第二条（偏移 20）：cputype 0x01000007
        b[28] = 0x01;
        b[29] = 0x00;
        b[30] = 0x00;
        b[31] = 0x07;
        return b;
    }

    // ---------- 工具 ----------

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name + "  —— " + detail);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.deleteIfExists(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
