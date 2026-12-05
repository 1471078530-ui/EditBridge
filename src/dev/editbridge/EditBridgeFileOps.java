package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;

import javax.swing.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 所有“真正动文件”的操作都在这里。
 * 好处：HTTP 接口和工具窗口面板共用同一套逻辑，行为完全一致。
 */
final class EditBridgeFileOps {

    private EditBridgeFileOps() {
    }

    /** 按名字找已打开的项目；名字为空时返回第一个项目 */
    static Project findProject(String name) {
        Project[] all = ProjectManager.getInstance().getOpenProjects();
        if (all.length == 0) {
            return null;
        }
        if (name == null || name.isEmpty()) {
            return all[0];
        }
        for (Project p : all) {
            if (name.equals(p.getName())) {
                return p;
            }
        }
        return all[0];
    }

    static List<String> projectNames() {
        List<String> names = new ArrayList<>();
        for (Project p : ProjectManager.getInstance().getOpenProjects()) {
            names.add(p.getName());
        }
        return names;
    }

    /** 把相对路径解析成绝对路径；开启“允许项目外”才放行绝对路径 */
    static Path resolve(Project project, String relPath) throws IOException {
        if (relPath == null || relPath.trim().isEmpty()) {
            throw new IOException("路径为空");
        }
        String cleaned = relPath.trim().replace('\\', '/');
        Path p = Paths.get(cleaned);
        boolean allowOutside = EditBridgeSettings.getInstance().d().allowOutsideProject;
        if (p.isAbsolute()) {
            if (!allowOutside) {
                throw new IOException("拒绝写入项目外路径：" + cleaned + "（可在 EditBridge 设置里放开）");
            }
            return p.normalize();
        }
        String base = project.getBasePath();
        if (base == null) {
            throw new IOException("项目没有本地根目录");
        }
        Path target = Paths.get(base).resolve(cleaned).normalize();
        if (!allowOutside && !target.startsWith(Paths.get(base))) {
            throw new IOException("路径越界：" + cleaned);
        }
        return target;
    }

    /**
     * 写文件：先落盘，再回到 IDE 线程刷新 VFS，最后按需在编辑器打开。
     * 返回相对项目根目录的路径，方便回显。
     */
    static String write(Project project, String relPath, String content, boolean open) throws IOException {
        return write(project, relPath, content, open, false);
    }

    /**
     * @param newApproved 这个新文件是否已经被用户批准过（批量确认时用，避免重复弹窗）
     */
    static String write(Project project, String relPath, String content, boolean open, boolean newApproved) throws IOException {
        return write(project, relPath, content, open, newApproved, false);
    }

    /**
     * @param overwrite 是否允许覆盖已有文件。AI 接口永远传 false —— 已有文件只能接着写。
     */
    static String write(Project project, String relPath, String content, boolean open,
                        boolean newApproved, boolean overwrite) throws IOException {
        Path target = resolve(project, relPath);

        // 硬规则：已有文件不许推翻重写，只能接着写
        if (Files.exists(target) && !overwrite) {
            throw new IOException("已有文件禁止重写（" + display(project, target)
                    + "），只能接着写：请改用 /append，或在 /write 里传 \"mode\":\"append\"");
        }

        // 关键规则：新文件必须经用户确认，否则一律不写
        if (!Files.exists(target) && !newApproved) {
            boolean ok = EditBridgeGuard.confirmCreate(project, java.util.Collections.singletonList(display(project, target)));
            if (!ok) {
                throw new IOException("已取消（未确认创建 " + display(project, target) + "）");
            }
        }

        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(target, content == null ? "" : content, StandardCharsets.UTF_8);

        if (open && EditBridgeSettings.getInstance().d().autoOpen) {
            openAndType(project, target, content == null ? "" : content);
        } else {
            refreshOnly(target);
        }
        return display(project, target);
    }

    /** 判断一批路径里哪些是“还不存在的新文件” */
    static java.util.List<String> newFilesAmong(Project project, java.util.List<String> relPaths) {
        java.util.List<String> result = new java.util.ArrayList<>();
        for (String rel : relPaths) {
            try {
                Path target = resolve(project, rel);
                if (!Files.exists(target)) {
                    result.add(display(project, target));
                }
            } catch (Exception ignored) {
                // 路径本身不合法，交给写入阶段去报错
            }
        }
        return result;
    }

    static String append(Project project, String relPath, String content) throws IOException {
        Path target = resolve(project, relPath);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String old = Files.exists(target) ? Files.readString(target, StandardCharsets.UTF_8) : "";
        Files.writeString(target, old + (content == null ? "" : content), StandardCharsets.UTF_8);
        refreshOnly(target);
        return display(project, target);
    }

    static void mkdir(Project project, String relPath) throws IOException {
        Path target = resolve(project, relPath);
        Files.createDirectories(target);
        refreshOnly(target);
    }

    static String read(Project project, String relPath) throws IOException {
        Path target = resolve(project, relPath);
        if (!Files.exists(target)) {
            throw new IOException("文件不存在：" + display(project, target));
        }
        return Files.readString(target, StandardCharsets.UTF_8);
    }

    /** 列出目录树，返回带缩进的纯文本（AI 读起来最省 token） */
    static String tree(Project project, String relPath, int depth) throws IOException {
        Path root = (relPath == null || relPath.isEmpty())
                ? Paths.get(project.getBasePath())
                : resolve(project, relPath);
        if (!Files.exists(root)) {
            throw new IOException("目录不存在");
        }
        final StringBuilder sb = new StringBuilder();
        final int max = Math.max(1, Math.min(depth, 6));
        final int baseDepth = root.getNameCount();
        // walkFileTree 才能在遇到忽略目录时直接剪枝，不再往下钻
        Files.walkFileTree(root, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class),
                max, new java.nio.file.SimpleFileVisitor<Path>() {
                    @Override
                    public java.nio.file.FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                        if (!dir.equals(root) && isIgnored(dir)) {
                            return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                        }
                        append(dir);
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }

                    @Override
                    public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                        if (!isIgnored(file)) {
                            append(file);
                        }
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }

                    private void append(Path p) {
                        int level = p.getNameCount() - baseDepth;
                        if (level <= 0) {
                            return;
                        }
                        sb.append("  ".repeat(level - 1)).append(p.getFileName());
                        if (Files.isDirectory(p)) {
                            sb.append('/');
                        }
                        sb.append('\n');
                    }
                });
        return sb.toString();
    }

    private static boolean isIgnored(Path p) {
        String name = p.getFileName() == null ? "" : p.getFileName().toString();
        return name.equals(".git") || name.equals(".idea") || name.equals(".DS_Store")
                || name.equals("build") || name.equals("out") || name.equals("target")
                || name.equals("node_modules") || name.startsWith("cmake-build-")
                || name.equals(".cache") || name.equals(".gradle");
    }

    /**
     * 精确片段替换：这是「改已有文件」的正路。
     * 只在原文里找到 oldText 那一段，把它换成 newText，其余内容一个字节都不动。
     * 找不到或匹配到多处（又没让全部替换）就报错，绝不猜。
     *
     * @param all true 表示替换所有匹配处；false 时要求唯一匹配
     * @return 实际替换了几处
     */
    static int edit(Project project, String relPath, String oldText, String newText, boolean all) throws IOException {
        Path target = resolve(project, relPath);
        if (!Files.exists(target)) {
            throw new IOException("文件不存在：" + display(project, target) + "（新建请用 /write）");
        }
        if (oldText == null || oldText.isEmpty()) {
            throw new IOException("old 不能为空：要说明改哪一段原文");
        }
        String text = Files.readString(target, StandardCharsets.UTF_8);
        int count = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(oldText, from);
            if (at < 0) {
                break;
            }
            count++;
            from = at + oldText.length();
        }
        if (count == 0) {
            throw new IOException("原文里找不到这段内容（" + display(project, target)
                    + "）：先用 GET /read 看一眼真实文本，注意空格、缩进、换行都要对上");
        }
        if (count > 1 && !all) {
            throw new IOException("这段内容出现了 " + count + " 次，无法确定改哪一处："
                    + "把 old 写得再长一点带上上下几行，或者传 \"all\":true 全部替换");
        }
        String replaced = all ? text.replace(oldText, newText == null ? "" : newText)
                : replaceFirst(text, oldText, newText == null ? "" : newText);
        Files.writeString(target, replaced, StandardCharsets.UTF_8);
        refreshOnly(target);
        openWithoutTyping(project, target);
        return count;
    }

    private static String replaceFirst(String text, String oldText, String newText) {
        int at = text.indexOf(oldText);
        return text.substring(0, at) + newText + text.substring(at + oldText.length());
    }

    /** 改完文件直接打开给用户看，但不放逐字动画（已有文件的改动应该立刻可见） */
    private static void openWithoutTyping(Project project, Path target) {
        if (!EditBridgeSettings.getInstance().d().autoOpen) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                return;
            }
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target);
            if (vf != null) {
                FileEditorManager.getInstance(project).openFile(vf, true);
            }
        });
    }

    private static void refreshOnly(Path target) {
        ApplicationManager.getApplication().invokeLater(() ->
                WriteCommandAction.runWriteCommandAction(null, () -> {
                    VirtualFileManager.getInstance().syncRefresh();
                    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target);
                }));
    }

    /** 打开文件，并让内容逐字“展开”出来；关掉开关或文件太大时直接一次性显示 */
    private static void openAndType(Project project, Path target, String content) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                return;
            }
            VirtualFileManager.getInstance().syncRefresh();
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target);
            if (vf == null) {
                return;
            }
            FileEditorManager.getInstance(project).openFile(vf, true);

            boolean wantTyping = EditBridgeSettings.getInstance().d().typewriter;
            long lines = content.chars().filter(c -> c == '\n').count() + 1;
            boolean tooBig = content.length() > 20000 || lines > 600;
            if (!wantTyping || tooBig || content.isEmpty()) {
                return;
            }
            // 等编辑器把 Document 建好再开始
            ApplicationManager.getApplication().invokeLater(() -> typeOut(project, vf, content));
        });
    }

    /**
     * 逐字展开动画：把文档清空，然后按缓动曲线一点点填回去。
     * 总时长 2.8 秒（相当于原来 2.2 秒的 0.8 倍速），用 smoothstep 缓动，
     * 起手慢、中间顺、收尾轻，看着是“流”出来的而不是一格一格跳。
     */
    private static void typeOut(Project project, VirtualFile vf, String content) {
        Document doc = FileDocumentManager.getInstance().getDocument(vf);
        if (doc == null) {
            return;
        }
        final int total = content.length();
        final int frameMs = 16;                 // ≈60fps
        final long durationMs = 2800L;          // 0.8 倍速慢放

        // 清空文档也要走命令，否则平台会抛“不能在命令外修改文档”
        runInCommand(project, "EditBridge 清空", () -> doc.setText(""));

        // 浮层：拿当前编辑器，失败就只是没有卡片，不影响写入
        EditBridgeOverlay overlay = null;
        try {
            Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
            if (editor != null) {
                overlay = EditBridgeOverlay.show(editor, display(project, Paths.get(vf.getPath())));
            }
        } catch (Throwable ignored) {
        }
        final EditBridgeOverlay card = overlay;
        final long startAt = System.currentTimeMillis();

        // 每一帧都通过 invokeLater 投递，保证处在 write-safe 上下文里
        Timer timer = new Timer(frameMs, null);
        timer.addActionListener(e -> ApplicationManager.getApplication().invokeLater(() -> {
            long elapsed = System.currentTimeMillis() - startAt;
            double progress = Math.min(1.0, elapsed / (double) durationMs);
            // smoothstep：3t² - 2t³，两端缓、中间快
            double eased = progress * progress * (3 - 2 * progress);

            int from = doc.getTextLength();
            boolean done = progress >= 1.0 || from >= total;
            if (done) {
                timer.stop();
                // 收尾补齐，确保内容一字不差
                if (from < total) {
                    String rest = content.substring(from);
                    runInCommand(project, "EditBridge 补齐", () -> doc.insertString(from, rest));
                }
                if (card != null) {
                    card.setProgress(1.0);
                    card.close();
                }
                runInCommand(project, "EditBridge 保存", () ->
                        FileDocumentManager.getInstance().saveDocument(doc));
                return;
            }

            int target = (int) Math.round(total * eased);
            int to = Math.min(total, Math.max(target, from + 1));
            String chunk = content.substring(from, to);
            runInCommand(project, "EditBridge 展开", () -> doc.insertString(from, chunk));
            if (card != null) {
                card.setProgress(to / (double) total);
            }
        }));
        timer.setCoalesce(true);
        timer.start();
    }

    /** 文档修改必须包在命令 + 写动作里，这是平台的硬性要求 */
    private static void runInCommand(Project project, String name, Runnable action) {
        CommandProcessor.getInstance().executeCommand(project,
                () -> ApplicationManager.getApplication().runWriteAction(action),
                name, null);
    }

    /** 转成相对项目根目录的短路径，用于日志和返回值 */
    static String display(Project project, Path target) {
        String base = project.getBasePath();
        if (base != null) {
            Path b = Paths.get(base);
            if (target.startsWith(b)) {
                return b.relativize(target).toString().replace('\\', '/');
            }
        }
        return target.toString();
    }
}
