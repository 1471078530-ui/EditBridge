package dev.editbridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Blender 检测器：只回答"这台机器上有没有 Blender、在哪、什么版本、什么架构、现在有没有在跑"。
 *
 * 设计约束（按 BLENDER-001 任务要求）：
 * 1. 只读文件，不启动 Blender 进程。版本从 .app 里的 Info.plist 读，不跑 blender --version。
 * 2. 不扫全盘。只看 /Applications、~/Applications、PATH 目录，都是固定的一层。
 * 3. 不写任何文件，不改 Blender 配置，不碰 Blender 项目。
 * 4. 不返回 CONNECTED 之类的假状态——找到 ≠ 连上。
 * 5. 整个类只依赖 JDK，不 import IntelliJ 平台类，这样可以脱离 IDE 单独编译测试。
 */
public final class BlenderDetector {

    /** 检测结果状态。注意没有 CONNECTED：本阶段只检测，不连接。 */
    enum Status {
        /** 一处候选都没有 */
        NOT_FOUND,
        /** 找到可执行文件，但读不出版本号 */
        FOUND,
        /** 找到可执行文件，版本也读到了 */
        READY,
        /** 找到了线索但结构不对（比如 .app 里缺可执行文件），或检测过程出错 */
        ERROR
    }

    /** 检测结果。字段名直接对应 GET /blender/status 的 JSON。 */
    static final class Result {
        boolean installed;
        boolean running;
        /** 读不到就是 null，不编造 */
        String version;
        String executablePath;
        /** arm64 / x86_64 / universal / unknown */
        String architecture;
        Status status = Status.NOT_FOUND;
        /** 无错误时为 null */
        String error;
        /** 这条结果是哪来的：custom / applications / user-applications / path */
        String source;

        /** 挑选最佳结果时用的优先级：能用的优先，其次能用但没版本，最后才是坏的 */
        int rank() {
            switch (status) {
                case READY:
                    return 3;
                case FOUND:
                    return 2;
                case ERROR:
                    return 1;
                default:
                    return 0;
            }
        }
    }

    private BlenderDetector() {
    }

    /** 生产入口：给 Server 用，返回一整段 JSON */
    static String json(String extraPath) {
        Result r = detect(extraPath);
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"ok\":true");
        sb.append(",\"status\":").append(quote(r.status.name()));
        sb.append(",\"installed\":").append(r.installed);
        sb.append(",\"running\":").append(r.running);
        sb.append(",\"version\":").append(quote(r.version));
        sb.append(",\"executablePath\":").append(quote(r.executablePath));
        sb.append(",\"architecture\":").append(quote(r.architecture));
        sb.append(",\"source\":").append(quote(r.source));
        sb.append(",\"error\":").append(quote(r.error));
        sb.append(",\"note\":").append(quote("仅检测，未连接 Blender"));
        return sb.append('}').toString();
    }

    /** 生产入口：用默认候选位置 + 系统 PATH */
    static Result detect(String extraPath) {
        return detect(extraPath, defaultCandidates(), defaultPathDirs(), true);
    }

    /**
     * 可注入版本的检测入口，测试用。
     *
     * @param extraPath    调用方显式指定的路径（?path=）
     * @param candidates   .app 或安装目录候选
     * @param pathDirs     PATH 里的目录，用来找 blender 命令
     * @param checkRunning 是否检查"正在运行"（测试里关掉，免得误判别的进程）
     */
    static Result detect(String extraPath, List<Path> candidates, List<Path> pathDirs, boolean checkRunning) {
        List<Result> hits = new ArrayList<>();
        try {
            // 1) 自定义路径优先：命令行参数 > 环境变量。两个都给了就看谁先命中
            for (String custom : customPaths(extraPath)) {
                Result r = inspect(Paths.get(custom), "custom");
                if (r != null) {
                    hits.add(r);
                }
            }
            // 2) 常见安装位置。/Applications 里带版本后缀的（Blender 4.2.app）也算
            for (Path p : candidates) {
                String source = isUnderHome(p) ? "user-applications" : "applications";
                Result r = inspect(p, source);
                if (r != null) {
                    hits.add(r);
                }
            }
            // 3) PATH 里的 blender 命令（Homebrew、官方安装脚本都会放这里）
            for (Path dir : pathDirs) {
                if (dir == null) {
                    continue;
                }
                Path exe = dir.resolve("blender");
                if (Files.isRegularFile(exe)) {
                    Result r = inspectExecutable(exe, "path");
                    if (r != null) {
                        hits.add(r);
                    }
                }
            }
        } catch (Throwable t) {
            // 任何意外都收成一个 ERROR，绝不把异常抛给 HTTP 层
            Result r = new Result();
            r.status = Status.ERROR;
            r.error = "检测过程出错：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : "：" + t.getMessage());
            return r;
        }

        Result best = null;
        for (Result r : hits) {
            if (best == null || r.rank() > best.rank()) {
                best = r;
            }
        }
        if (best == null) {
            Result r = new Result();
            r.status = Status.NOT_FOUND;
            r.installed = false;
            if (checkRunning) {
                r.running = isBlenderRunning();
            }
            return r;
        }
        if (checkRunning) {
            best.running = isBlenderRunning();
        }
        return best;
    }

    /** 显式路径来源：?path= 参数 + EDITBRIDGE_BLENDER_PATH 环境变量 */
    private static List<String> customPaths(String extraPath) {
        List<String> list = new ArrayList<>();
        if (extraPath != null && !extraPath.trim().isEmpty()) {
            list.add(extraPath.trim());
        }
        try {
            String env = System.getenv("EDITBRIDGE_BLENDER_PATH");
            if (env != null && !env.trim().isEmpty()) {
                list.add(env.trim());
            }
        } catch (Throwable ignored) {
            // 某些受限环境不允许读环境变量，忽略即可
        }
        return list;
    }

    /** 默认候选：/Applications/Blender.app、~/Applications/Blender.app，以及 /Applications 下带版本号的 .app */
    static List<Path> defaultCandidates() {
        Set<Path> set = new LinkedHashSet<>();
        set.add(Paths.get("/Applications/Blender.app"));
        String home = System.getProperty("user.home");
        if (home != null && !home.isEmpty()) {
            set.add(Paths.get(home, "Applications", "Blender.app"));
        }
        set.addAll(scanApplications());
        return new ArrayList<>(set);
    }

    /**
     * 扫 /Applications 这一层，找 Blender 开头的 .app。
     * 只列目录不递归，几百个条目以内，且目录读不了就直接返回空。
     */
    private static List<Path> scanApplications() {
        List<Path> found = new ArrayList<>();
        Path dir = Paths.get("/Applications");
        if (!Files.isDirectory(dir)) {
            return found;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String name = p.getFileName() == null ? "" : p.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.startsWith("blender") && lower.endsWith(".app")) {
                    found.add(p);
                }
            }
        } catch (Throwable ignored) {
            // 没权限读 /Applications 也不该让整个接口挂掉
        }
        return found;
    }

    /** 系统 PATH 拆成目录列表 */
    static List<Path> defaultPathDirs() {
        List<Path> list = new ArrayList<>();
        try {
            String path = System.getenv("PATH");
            if (path != null) {
                for (String s : path.split(":")) {
                    if (!s.trim().isEmpty()) {
                        list.add(Paths.get(s.trim()));
                    }
                }
            }
        } catch (Throwable ignored) {
            // 同上
        }
        return list;
    }

    /**
     * 看一个候选路径到底是什么。
     *
     * @return null 表示"这个候选不存在，跳过"；非 null 表示有结论（含 ERROR）
     */
    private static Result inspect(Path candidate, String source) {
        try {
            if (candidate == null || !Files.exists(candidate)) {
                return null;
            }
            if (Files.isDirectory(candidate)) {
                String name = candidate.getFileName() == null ? "" : candidate.getFileName().toString();
                if (name.toLowerCase(Locale.ROOT).endsWith(".app")) {
                    // macOS 应用包：可执行文件固定在这个位置
                    Path exe = candidate.resolve("Contents").resolve("MacOS").resolve("Blender");
                    if (Files.isRegularFile(exe)) {
                        return inspectExecutable(exe, source);
                    }
                    Result r = new Result();
                    r.status = Status.ERROR;
                    r.installed = true;
                    r.source = source;
                    r.executablePath = null;
                    r.error = "找到 " + candidate + "，但里面没有可执行文件 Contents/MacOS/Blender";
                    return r;
                }
                // 非 .app 的目录（Linux 解压版那种结构）：目录下找 blender
                Path exe = candidate.resolve("blender");
                if (Files.isRegularFile(exe)) {
                    return inspectExecutable(exe, source);
                }
                return null;
            }
            if (Files.isRegularFile(candidate)) {
                if (Files.isExecutable(candidate)) {
                    return inspectExecutable(candidate, source);
                }
                // 用户显式指了个文件但不可执行，这才是需要告诉他的错误
                if ("custom".equals(source)) {
                    Result r = new Result();
                    r.status = Status.ERROR;
                    r.installed = true;
                    r.source = source;
                    r.executablePath = candidate.toAbsolutePath().toString();
                    r.error = "指定的路径不是可执行文件：" + candidate;
                    return r;
                }
            }
            return null;
        } catch (Throwable t) {
            Result r = new Result();
            r.status = Status.ERROR;
            r.source = source;
            r.error = "读取 " + candidate + " 失败：" + t.getClass().getSimpleName();
            return r;
        }
    }

    /** 已经确认是可执行文件了，补版本和架构 */
    private static Result inspectExecutable(Path exe, String source) {
        Result r = new Result();
        r.installed = true;
        r.source = source;
        // PATH 里拿到的常常是符号链接（/usr/local/bin/blender → /Applications/Blender.app/...），
        // 必须解析真身，否则顺着链接往上找不到 Info.plist，版本就白丢了
        Path real = exe;
        try {
            real = exe.toRealPath();
        } catch (Throwable ignored) {
            // 解析失败就用原路径，后面读不到版本会报 FOUND
        }
        r.executablePath = real.toAbsolutePath().toString();
        r.version = readVersion(real);
        r.architecture = machOArch(real);
        if (r.version != null) {
            r.status = Status.READY;
        } else {
            // 能找到但版本读不出：如实报 FOUND，不猜
            r.status = Status.FOUND;
            r.error = "找到可执行文件，但读不到版本号（Info.plist 缺失或不是 XML 格式）";
        }
        return r;
    }

    /**
     * 版本号：从 .app/Contents/Info.plist 的 CFBundleShortVersionString 读。
     * 纯文件读取，零进程。从可执行文件往上最多找 3 层，兼容不同的目录结构。
     */
    static String readVersion(Path exe) {
        Path dir = exe.getParent();
        for (int i = 0; i < 3 && dir != null; i++) {
            Path plist = dir.resolve("Info.plist");
            String v = readPlistVersion(plist);
            if (v != null) {
                return v;
            }
            dir = dir.getParent();
        }
        return null;
    }

    /** 解析 Info.plist 里的版本号；文件过大或不是 XML 就返回 null */
    static String readPlistVersion(Path plist) {
        try {
            if (!Files.isRegularFile(plist)) {
                return null;
            }
            // 正常 Blender 的 plist 只有几 KB，超过 1MB 的直接跳过，避免读到奇怪文件
            if (Files.size(plist) > 1_000_000L) {
                return null;
            }
            String text = new String(Files.readAllBytes(plist), StandardCharsets.UTF_8);
            if (!text.contains("CFBundleShortVersionString")) {
                return null;
            }
            Matcher m = Pattern
                    .compile("CFBundleShortVersionString</key>\\s*<string>([^<]{1,40})</string>")
                    .matcher(text);
            if (m.find()) {
                return m.group(1).trim();
            }
        } catch (Throwable ignored) {
            // 读不了就当读不到版本，由上层报 FOUND
        }
        return null;
    }

    /**
     * 读 Mach-O 头部判断架构，只看文件前 256 字节，不加载整个二进制。
     * 0xFEEDFACF = 64 位单架构；0xCAFEBABE = 多架构（universal / fat）。
     */
    static String machOArch(Path exe) {
        byte[] head = new byte[256];
        int n;
        try (InputStream in = Files.newInputStream(exe)) {
            n = in.readNBytes(head, 0, head.length);
        } catch (Throwable t) {
            return "unknown";
        }
        if (n < 8) {
            return "unknown";
        }
        int magicBE = ((head[0] & 0xff) << 24) | ((head[1] & 0xff) << 16)
                | ((head[2] & 0xff) << 8) | (head[3] & 0xff);
        if (magicBE == 0xCAFEBABE) {
            int narch = beInt(head, 4);
            Set<String> set = new LinkedHashSet<>();
            for (int i = 0; i < Math.min(Math.max(narch, 0), 8); i++) {
                int off = 8 + i * 20;
                if (off + 4 > n) {
                    break;
                }
                set.add(cpuName(beInt(head, off)));
            }
            set.remove("unknown");
            if (set.size() >= 2) {
                return "universal";
            }
            return set.isEmpty() ? "unknown" : set.iterator().next();
        }
        // 单架构文件是小端存的：把 magic 按小端再读一次
        int magicLE = ((head[3] & 0xff) << 24) | ((head[2] & 0xff) << 16)
                | ((head[1] & 0xff) << 8) | (head[0] & 0xff);
        if (magicLE == 0xFEEDFACF || magicLE == 0xFEEDFACE) {
            return cpuName(leInt(head, 4));
        }
        return "unknown";
    }

    /** cputype 转成人话。0x0100000C 是 arm64，0x01000007 是 x86_64 */
    private static String cpuName(int cputype) {
        if (cputype == 0x0100000C || cputype == 12) {
            return "arm64";
        }
        if (cputype == 0x01000007 || cputype == 7) {
            return "x86_64";
        }
        return "unknown";
    }

    private static int beInt(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16)
                | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    private static int leInt(byte[] b, int off) {
        return ((b[off + 3] & 0xff) << 24) | ((b[off + 2] & 0xff) << 16)
                | ((b[off + 1] & 0xff) << 8) | (b[off] & 0xff);
    }

    /**
     * 现在有没有 Blender 在跑。只读进程列表，不启动、不挂起任何进程。
     * 用可执行文件名精确匹配，避免把名字里带 Blender 的别的程序算进去。
     */
    static boolean isBlenderRunning() {
        try (Stream<ProcessHandle> all = ProcessHandle.allProcesses()) {
            return all.anyMatch(ph -> {
                try {
                    Optional<String> cmd = ph.info().command();
                    if (cmd.isPresent()) {
                        String c = cmd.get();
                        int slash = c.lastIndexOf('/');
                        String name = slash < 0 ? c : c.substring(slash + 1);
                        if ("Blender".equals(name) || "blender".equals(name)) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                    // 某些进程读不到信息，跳过
                }
                return false;
            });
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isUnderHome(Path p) {
        String home = System.getProperty("user.home");
        return home != null && !home.isEmpty() && p.toAbsolutePath().toString().startsWith(home);
    }

    private static String quote(String s) {
        return s == null ? "null" : MiniJson.quote(s);
    }

    /** 给 helpHtml 之类的文档用：默认候选位置清单 */
    static String candidatesText() {
        StringBuilder sb = new StringBuilder();
        for (Path p : defaultCandidates()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(p);
        }
        return sb.toString();
    }
}
