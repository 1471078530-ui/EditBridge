package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * 一次把「AI 想知道的东西」给全：当前打开的文件、选中的代码、项目结构、最近改过的文件。
 * 这样 AI 不用问用户「你现在在改哪个文件」。
 */
final class EditBridgeContext {

    private EditBridgeContext() {
    }

    /** 组装成 JSON；tree 为 false 时不带目录树，省 token */
    static String json(Project project, boolean includeTree) throws IOException {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"ok\":true");
        sb.append(",\"project\":").append(MiniJson.quote(project.getName()));
        sb.append(",\"root\":").append(MiniJson.quote(String.valueOf(project.getBasePath())));

        // 当前编辑器状态必须在 EDT 上读
        Snapshot snap = snapshot(project);
        if (snap.file != null) {
            sb.append(",\"openFile\":").append(MiniJson.quote(snap.file));
        }
        if (snap.selection != null && !snap.selection.isEmpty()) {
            sb.append(",\"selection\":{")
                    .append("\"startLine\":").append(snap.startLine)
                    .append(",\"endLine\":").append(snap.endLine)
                    .append(",\"text\":").append(MiniJson.quote(snap.selection))
                    .append('}');
        }
        if (snap.caretLine > 0) {
            sb.append(",\"caretLine\":").append(snap.caretLine);
        }

        // 最近改过的文件：按修改时间倒序，AI 一看就知道刚才在动哪儿
        sb.append(",\"recent\":[");
        List<Path> recent = recentFiles(project, 8);
        for (int i = 0; i < recent.size(); i++) {
            Path p = recent.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"path\":").append(MiniJson.quote(EditBridgeFileOps.display(project, p)))
                    .append(",\"bytes\":").append(sizeOf(p))
                    .append(",\"modified\":").append(Files.getLastModifiedTime(p).toMillis())
                    .append('}');
        }
        sb.append(']');

        if (includeTree) {
            sb.append(",\"tree\":").append(MiniJson.quote(EditBridgeFileOps.tree(project, "", 2)));
        }
        return sb.append('}').toString();
    }

    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }

    private static List<Path> recentFiles(Project project, int limit) {
        List<Path> result = new ArrayList<>();
        String base = project.getBasePath();
        if (base == null) {
            return result;
        }
        Path root = Paths.get(base);
        try (Stream<Path> stream = Files.walk(root, 4)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> !isNoise(p))
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return !n.endsWith(".class") && !n.endsWith(".o") && !n.endsWith(".a");
                    })
                    .sorted(Comparator.comparingLong((Path p) -> {
                        try {
                            return -Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException e) {
                            return Long.MAX_VALUE;
                        }
                    }))
                    .limit(limit)
                    .forEach(result::add);
        } catch (Exception ignored) {
        }
        return result;
    }

    private static boolean isNoise(Path p) {
        for (Path part : p) {
            String n = part.toString();
            if (n.equals(".git") || n.equals(".idea") || n.equals("build") || n.equals("out")
                    || n.equals("target") || n.equals("node_modules") || n.startsWith("cmake-build-")
                    || n.equals(".gradle") || n.equals(".cache")) {
                return true;
            }
        }
        String name = p.getFileName().toString();
        return name.equals(".DS_Store");
    }

    /** 一次快照：当前打开的文件 + 选区 + 光标行 */
    private static class Snapshot {
        String file;
        String selection;
        int startLine;
        int endLine;
        int caretLine;
    }

    private static Snapshot snapshot(Project project) {
        final Snapshot snap = new Snapshot();
        if (project.isDisposed()) {
            return snap;
        }
        final AtomicReference<Snapshot> ref = new AtomicReference<>(snap);
        Runnable read = () -> {
            try {
                FileEditorManager fem = FileEditorManager.getInstance(project);
                VirtualFile vf = fem.getSelectedFiles().length > 0 ? fem.getSelectedFiles()[0] : null;
                if (vf != null && !vf.isDirectory()) {
                    ref.get().file = EditBridgeFileOps.display(project, Paths.get(vf.getPath()));
                }
                Editor editor = fem.getSelectedTextEditor();
                if (editor != null) {
                    ref.get().caretLine = editor.getCaretModel().getLogicalPosition().line + 1;
                    String sel = editor.getSelectionModel().getSelectedText();
                    if (sel != null && !sel.isEmpty()) {
                        // 选太长就截断，避免把整个文件塞进上下文
                        ref.get().selection = sel.length() > 12000 ? sel.substring(0, 12000) + "\n…（已截断）" : sel;
                        ref.get().startLine = editor.getSelectionModel().getSelectionStartPosition() != null
                                ? editor.getDocument().getLineNumber(editor.getSelectionModel().getSelectionStart()) + 1 : 0;
                        ref.get().endLine = editor.getSelectionModel().getSelectionEndPosition() != null
                                ? editor.getDocument().getLineNumber(editor.getSelectionModel().getSelectionEnd()) + 1 : 0;
                    }
                }
            } catch (Throwable ignored) {
                // 读不到就返回空快照，不影响其它字段
            }
        };
        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                read.run();
            } else {
                ApplicationManager.getApplication().invokeAndWait(read);
            }
        } catch (Throwable ignored) {
        }
        return ref.get();
    }

    /** 读某文件里的某几行，给 AI 精确改代码用 */
    static String lines(Project project, String relPath, int startLine, int endLine) throws IOException {
        Path target = EditBridgeFileOps.resolve(project, relPath);
        if (!Files.exists(target)) {
            throw new IOException("文件不存在：" + EditBridgeFileOps.display(project, target));
        }
        List<String> all = Files.readAllLines(target, StandardCharsets.UTF_8);
        int from = Math.max(1, startLine);
        int to = endLine <= 0 ? all.size() : Math.min(all.size(), endLine);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to; i++) {
            sb.append(String.format("%4d| ", i)).append(all.get(i - 1)).append('\n');
        }
        return sb.toString();
    }

    /** 让 AI 打开某个文件（用于「你去看一眼这个文件」） */
    static void open(Project project, String relPath) throws IOException {
        Path target = EditBridgeFileOps.resolve(project, relPath);
        ApplicationManager.getApplication().invokeLater(() -> {
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target);
            if (vf != null) {
                FileEditorManager.getInstance(project).openFile(vf, true);
            }
        });
    }
}
