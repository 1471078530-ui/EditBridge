package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidator;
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

    /** 系统原生确认框：任何平台都能用，作为自绘卡片的兜底 */
    private static int askNative(Project project, String message) {
        return Messages.showYesNoDialog(project, message,
                "EditBridge · Create new files", "Allow", "Don't create", Messages.getQuestionIcon()) == Messages.YES
                ? EditBridgeConfirmDialog.ALLOW : EditBridgeConfirmDialog.DENY;
    }

    /**
     * 剪贴板里的代码块没有路径时，问用户这段代码该写到哪。
     * 返回 null 表示用户取消（那就什么都不写）。
     * 这个框永远不阻塞自动流程超过一会：它是模态的，用户不回答就不往下走，符合“不猜路径”的底线。
     */
    static String askPath(Project project, String guess) {
        final String[] out = {null};
        Runnable show = () -> {
            try {
                String v = Messages.showInputDialog(project,
                        "The clipboard has a code block with no file path.\n"
                                + "Type where it should go, relative to the project root.\n"
                                + "Leave it empty and click Cancel to ignore it.",
                        "EditBridge · Where should this code go?",
                        Messages.getQuestionIcon(),
                        guess,
                        new InputValidator() {
                            @Override
                            public boolean checkInput(String input) {
                                // 允许在输入过程中暂时不合法，只在确认时严格校验
                                return true;
                            }

                            @Override
                            public boolean canClose(String input) {
                                return EditBridgeParser.looksLikePath(input);
                            }
                        });
                out[0] = v == null ? null : v.trim();
            } catch (Throwable t) {
                EditBridgeServer.log("询问文件路径的输入框失败：" + t);
                out[0] = null;
            }
        };
        try {
            if (ApplicationManager.getApplication().isDispatchThread()) {
                show.run();
            } else {
                ApplicationManager.getApplication().invokeAndWait(show);
            }
        } catch (Throwable t) {
            EditBridgeServer.log("询问文件路径失败，按取消处理：" + t);
            return null;
        }
        if (out[0] == null || out[0].isEmpty()) {
            EditBridgeServer.log("用户取消了手填路径，这段代码不写入");
            return null;
        }
        return out[0];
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
        sb.append("An AI wants to create ").append(newFiles.size()).append(" new file(s):\n\n");
        for (int i = 0; i < newFiles.size() && i < 20; i++) {
            sb.append("  · ").append(newFiles.get(i)).append('\n');
        }
        if (newFiles.size() > 20) {
            sb.append("  …and ").append(newFiles.size() - 20).append(" more\n");
        }
        sb.append("\nAllow? Choosing \"Don't create\" writes nothing.");

        final int[] answer = {EditBridgeConfirmDialog.DENY};
        final String message = sb.toString();
        Runnable show = () -> {
            // 非 macOS 默认走系统原生框：自绘卡片的层叠/圆角在 Windows、Linux 上不可控
            if (EditBridgeSettings.getInstance().d().nativeDialog) {
                answer[0] = askNative(project, message);
                return;
            }
            try {
                // 自绘的 macOS 风格确认框
                answer[0] = EditBridgeConfirmDialog.askDetailed(project, newFiles);
            } catch (Throwable t) {
                // 万一自绘失败，退回平台原生询问框，绝不放行
                EditBridgeServer.log("自绘确认框失败，退回系统对话框：" + t);
                answer[0] = askNative(project, message);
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
        // 三种情况分开记：真人点了 Don't create / 点了 Allow / 窗口被外部关掉（没做选择）
        if (answer[0] == EditBridgeConfirmDialog.ALLOW) {
            EditBridgeServer.log("用户允许创建 " + newFiles.size() + " 个新文件");
        } else if (!EditBridgeSettings.getInstance().d().nativeDialog && !EditBridgeConfirmDialog.lastDecided) {
            EditBridgeServer.log("确认框被外部关闭（用户没做选择），按拒绝处理，已全部跳过 " + newFiles.size() + " 个");
        } else {
            EditBridgeServer.log("用户拒绝创建，已全部跳过 " + newFiles.size() + " 个");
        }
        return answer[0] == EditBridgeConfirmDialog.ALLOW;
    }
}
