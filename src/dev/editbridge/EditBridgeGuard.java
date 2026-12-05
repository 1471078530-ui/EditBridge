package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;

import java.util.List;

/**
 * 新建文件的“闸门”。
 * 所有 AI —— 不管是从粘贴区进来的，还是走 HTTP 接口的 —— 只要想创建新文件，
 * 都必须先经过这里弹窗确认。用户点“不要创建”，文件就不会被写出来。
 */
final class EditBridgeGuard {

    /** 信任窗口：到期时间点 + 生效的项目名（只对同一项目生效） */
    private static volatile long trustUntil = 0L;
    private static volatile String trustProject = "";

    /** 信任时长：10 分钟。够写完一批小文件，又不至于一整天无声放行 */
    private static final long TRUST_MS = 10 * 60 * 1000L;

    private EditBridgeGuard() {
    }

    /** 现在是否处在用户授权的免问窗口里 */
    static boolean isTrusted(Project project) {
        if (System.currentTimeMillis() >= trustUntil) {
            return false;
        }
        String name = project == null ? "" : project.getName();
        return name.equals(trustProject);
    }

    /** 剩余信任时间（秒），给面板显示用；0 表示没有 */
    static long trustRemainingSeconds() {
        long left = trustUntil - System.currentTimeMillis();
        return left <= 0 ? 0 : left / 1000;
    }

    static void clearTrust() {
        trustUntil = 0L;
        trustProject = "";
    }

    /**
     * 询问是否允许创建这些文件。
     * 在非 EDT 线程调用时会阻塞等待用户回答（HTTP 请求也就等着），这是故意的。
     */
    static boolean confirmCreate(Project project, List<String> newFiles) {
        if (newFiles == null || newFiles.isEmpty()) {
            return true;
        }
        // 没开确认开关，或者项目已经关了，直接拒绝，绝不放行
        if (!EditBridgeSettings.getInstance().d().confirmNewFiles) {
            return true;
        }
        if (project == null || project.isDisposed()) {
            return false;
        }
        if (isTrusted(project)) {
            EditBridgeServer.log("在 10 分钟信任窗口内，直接放行 " + newFiles.size() + " 个新文件（剩余 "
                    + trustRemainingSeconds() + " 秒）");
            return true;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("有 AI 想要新建 ").append(newFiles.size()).append(" 个文件：\n\n");
        for (int i = 0; i < newFiles.size() && i < 20; i++) {
            sb.append("  · ").append(newFiles.get(i)).append('\n');
        }
        if (newFiles.size() > 20) {
            sb.append("  … 还有 ").append(newFiles.size() - 20).append(" 个\n");
        }
        sb.append("\n允许创建吗？点“不要创建”则一个文件都不会写入。");

        final int[] answer = {EditBridgeConfirmDialog.DENY};
        Runnable show = () -> {
            try {
                // 自绘的 macOS 风格确认框
                answer[0] = EditBridgeConfirmDialog.askDetailed(project, newFiles);
            } catch (Throwable t) {
                // 万一自绘失败，退回平台原生询问框，绝不放行
                EditBridgeServer.log("自绘确认框失败，退回系统对话框：" + t);
                answer[0] = Messages.showYesNoDialog(project, sb.toString(),
                        "EditBridge · 新建文件确认", "允许创建", "不要创建", Messages.getQuestionIcon()) == Messages.YES
                        ? EditBridgeConfirmDialog.ALLOW : EditBridgeConfirmDialog.DENY;
            }
        };

        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                show.run();
            } else {
                ApplicationManager.getApplication().invokeAndWait(show);
            }
        } catch (Throwable t) {
            // 弹窗本身出问题，一律按“不允许”处理，安全优先
            EditBridgeServer.log("确认弹窗失败，按拒绝处理：" + t);
            return false;
        }
        if (answer[0] == EditBridgeConfirmDialog.ALLOW_AND_TRUST) {
            trustUntil = System.currentTimeMillis() + TRUST_MS;
            trustProject = project.getName();
            EditBridgeServer.log("用户允许创建 " + newFiles.size() + " 个新文件，并开启 10 分钟免问窗口");
            return true;
        }
        EditBridgeServer.log(answer[0] == EditBridgeConfirmDialog.ALLOW
                ? "用户允许创建 " + newFiles.size() + " 个新文件"
                : "用户拒绝创建，已全部跳过");
        return answer[0] == EditBridgeConfirmDialog.ALLOW;
    }
}
