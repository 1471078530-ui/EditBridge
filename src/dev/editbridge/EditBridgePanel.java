package dev.editbridge;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * EditBridge 工具窗口面板。
 * 分区：状态栏 / 粘贴区（带实时识别） / 本次写入结果 / 日志。
 * 写入结果单独一块且可点击直接打开文件，不用去日志里翻。
 */
public class EditBridgePanel extends JPanel implements Disposable {

    private final Project project;
    private final JTextArea pasteArea = new JTextArea();
    private final JTextArea logArea = new JTextArea();
    private final JBLabel statusLabel = new JBLabel();
    private final JBLabel detectLabel = new JBLabel(" ");
    private final JBTextField defaultName = new JBTextField("main.cpp");
    private final JPanel resultList = new JPanel();
    /** 免问窗口生效时才显示，用来立刻收回放行权限 */
    private final JButton cancelTrust = new JButton("取消免问");
    private final Consumer<String> logListener;

    /** 成功绿、失败红 */
    private static final Color OK_COLOR = new Color(0x2E, 0xA0, 0x43);
    private static final Color FAIL_COLOR = new Color(0xD1, 0x24, 0x2F);

    public EditBridgePanel(Project project) {
        super(new BorderLayout());
        this.project = project;
        setBorder(JBUI.Borders.empty(6));
        add(buildHeader(), BorderLayout.NORTH);
        add(buildCenter(), BorderLayout.CENTER);
        add(buildFooter(), BorderLayout.SOUTH);

        // 监听服务端日志，外部 AI 写文件时面板也能看到
        logListener = this::appendLog;
        EditBridgeServer.addListener(logListener);

        startStatusTimer();
        refreshStatus();
    }

    // ---------------- 头部 ----------------

    private JComponent buildHeader() {
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setBorder(JBUI.Borders.empty(0, 2, 8, 2));

        statusLabel.setText("正在检查服务…");
        header.add(statusLabel, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton toggle = new JButton("启动/重启");
        toggle.addActionListener(e -> {
            String result = EditBridgeServer.isRunning() ? EditBridgeServer.restart() : EditBridgeServer.start();
            appendLog(result);
            refreshStatus();
        });
        JButton openPage = new JButton("接口文档");
        openPage.addActionListener(e -> {
            if (EditBridgeServer.isRunning()) {
                BrowserUtil.browse(EditBridgeServer.url());
            } else {
                appendLog("服务还没启动");
            }
        });
        cancelTrust.setToolTipText("立刻结束 10 分钟免问窗口，之后新建文件重新弹窗");
        cancelTrust.setVisible(false);
        cancelTrust.addActionListener(e -> {
            EditBridgeGuard.clearTrust();
            appendLog("已取消免问窗口，之后新建文件会重新弹窗确认");
            refreshStatus();
        });
        buttons.add(cancelTrust);
        buttons.add(toggle);
        buttons.add(openPage);
        header.add(buttons, BorderLayout.EAST);
        return header;
    }

    // ---------------- 中部 ----------------

    private JComponent buildCenter() {
        // ---- 粘贴区 ----
        pasteArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, JBUI.scale(12)));
        pasteArea.setLineWrap(false);
        pasteArea.setToolTipText("把任意 AI 返回的内容整段粘进来，点下方「解析并写入项目」");

        // 粘贴即识别：边贴边告诉你会写几个文件，不用点按钮才知道
        pasteArea.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                refreshDetect();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                refreshDetect();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                refreshDetect();
            }
        });

        JPanel pasteTop = new JPanel(new BorderLayout(6, 0));
        pasteTop.add(new JBLabel("AI 回复粘贴区"), BorderLayout.WEST);

        JPanel rightBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        detectLabel.setForeground(new Color(0x6B, 0x72, 0x80));
        rightBox.add(detectLabel);
        rightBox.add(new JBLabel("没识别到标记就写到："));
        defaultName.setColumns(12);
        rightBox.add(defaultName);
        pasteTop.add(rightBox, BorderLayout.EAST);

        JPanel pasteBlock = new JPanel(new BorderLayout(0, 4));
        pasteBlock.add(pasteTop, BorderLayout.NORTH);
        pasteBlock.add(new JBScrollPane(pasteArea), BorderLayout.CENTER);

        // ---- 本次写入结果：一眼看清刚动了哪些文件 ----
        resultList.setLayout(new BoxLayout(resultList, BoxLayout.Y_AXIS));
        resultList.setBorder(JBUI.Borders.empty(2, 4));
        JPanel resultWrap = new JPanel(new BorderLayout(0, 4));
        resultWrap.add(new JBLabel("本次写入"), BorderLayout.NORTH);
        resultWrap.add(new JBScrollPane(resultList), BorderLayout.CENTER);

        // ---- 日志 ----
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, JBUI.scale(12)));
        JPanel logBlock = new JPanel(new BorderLayout(0, 4));
        logBlock.add(new JBLabel("日志"), BorderLayout.NORTH);
        logBlock.add(new JBScrollPane(logArea), BorderLayout.CENTER);

        JSplitPane lower = new JSplitPane(JSplitPane.VERTICAL_SPLIT, resultWrap, logBlock);
        lower.setResizeWeight(0.42);
        lower.setDividerSize(6);
        lower.setBorder(null);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, pasteBlock, lower);
        split.setResizeWeight(0.58);
        split.setDividerSize(6);
        split.setBorder(null);
        return split;
    }

    // ---------------- 底部按钮 ----------------

    private JComponent buildFooter() {
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 6));

        JButton clipboard = new JButton("从剪贴板写入");
        clipboard.setToolTipText("一步到位：读剪贴板 → 解析 → 写入，省掉粘贴和点按钮两步");
        clipboard.addActionListener(e -> writeFromClipboard());
        footer.add(clipboard);

        JButton write = new JButton("解析并写入项目");
        write.addActionListener(e -> doWrite(pasteArea.getText()));
        footer.add(write);

        JButton copyPrompt = new JButton("复制提示词");
        copyPrompt.setToolTipText("给 AI 的开头说明，让它按 EditBridge 格式输出");
        copyPrompt.addActionListener(e -> {
            CopyPasteManager.getInstance().setContents(new StringSelection(EditBridgeParser.aiPrompt()));
            appendLog("提示词已复制，粘贴到豆包 / ChatGPT / Claude 对话框开头即可");
        });
        footer.add(copyPrompt);

        JButton copyApi = new JButton("复制接口用法");
        copyApi.setToolTipText("让 AI 直接调本地接口改文件，完全不用复制粘贴");
        copyApi.addActionListener(e -> {
            CopyPasteManager.getInstance().setContents(new StringSelection(apiSnippet()));
            appendLog("接口用法已复制，发给能发网络请求的 AI / Agent 即可");
        });
        footer.add(copyApi);

        JButton clear = new JButton("清空");
        clear.addActionListener(e -> {
            pasteArea.setText("");
            logArea.setText("");
            clearResults();
        });
        footer.add(clear);
        return footer;
    }

    /** 给会调接口的 AI 看的一段说明，含上下文接口 */
    private String apiSnippet() {
        String url = EditBridgeServer.isRunning() ? EditBridgeServer.url()
                : "http://127.0.0.1:" + EditBridgeSettings.getInstance().d().port;
        return "本机有 EditBridge 插件在 " + url + "，你可以直接改我的 CLion 项目，不用我复制粘贴。\n\n"
                + "先看上下文（当前打开的文件、我选中的代码、最近改动、目录树）：\n"
                + "  curl " + url + "/context\n\n"
                + "新建文件（会弹窗问我，我拒绝就写不进去）：\n"
                + "  curl -X POST " + url + "/write -H 'Content-Type: application/json' \\\n"
                + "    -d '{\"path\":\"src/new.cpp\",\"content\":\"...\"}'\n\n"
                + "改已有文件（只替换 old 那一段，别整篇重发）：\n"
                + "  curl -X POST " + url + "/edit -H 'Content-Type: application/json' \\\n"
                + "    -d '{\"path\":\"src/main.cpp\",\"old\":\"原样的一段\",\"new\":\"新的那段\"}'\n\n"
                + "往已有文件末尾加代码：POST /append\n"
                + "看某文件第 10-40 行：GET /lines?path=src/main.cpp&from=10&to=40";
    }

    // ---------------- 写入 ----------------

    /** 从剪贴板一步写入 */
    private void writeFromClipboard() {
        String text = null;
        try {
            text = CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor);
        } catch (Exception ex) {
            appendLog("读剪贴板失败：" + ex.getMessage());
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            appendLog("剪贴板里没有文本");
            return;
        }
        pasteArea.setText(text);
        appendLog("已从剪贴板取到 " + text.length() + " 字符，开始解析");
        doWrite(text);
    }

    /** 粘贴区内容变化时，实时显示识别结果 */
    private void refreshDetect() {
        String text = pasteArea.getText();
        if (text == null || text.trim().isEmpty()) {
            detectLabel.setText(" ");
            return;
        }
        int n = EditBridgeParser.parse(text).size();
        if (n == 0) {
            String fallback = defaultName.getText().trim();
            detectLabel.setText(fallback.isEmpty() ? "没识别到文件标记" : "将按默认名写入 1 个");
        } else {
            detectLabel.setText("识别到 " + n + " 个文件");
        }
    }

    /** 核心动作：把文本解析成文件并写入 */
    private void doWrite(String text) {
        if (text == null || text.trim().isEmpty()) {
            appendLog("粘贴区是空的");
            return;
        }
        List<EditBridgeParser.Block> blocks = EditBridgeParser.parse(text);
        if (blocks.isEmpty()) {
            String fallback = defaultName.getText().trim();
            if (fallback.isEmpty()) {
                appendLog("没识别到 <<<FILE: ...>>> 或 ```path=...``` 标记，默认文件名也是空的");
                return;
            }
            blocks = new ArrayList<>();
            blocks.add(new EditBridgeParser.Block(fallback, text));
            appendLog("没识别到文件标记，按默认文件名写入：" + fallback);
        }

        // 先查清楚哪些是“新文件”，一次问清楚，避免逐个弹窗
        List<String> relPaths = new ArrayList<>();
        for (EditBridgeParser.Block b : blocks) {
            relPaths.add(b.path);
        }
        List<String> newFiles = EditBridgeFileOps.newFilesAmong(project, relPaths);
        boolean approvedNew = false;
        if (!newFiles.isEmpty()) {
            approvedNew = EditBridgeGuard.confirmCreate(project, newFiles);
            if (!approvedNew) {
                // 用户拒绝：把新文件全部剔除，只写已在项目里的文件
                List<EditBridgeParser.Block> kept = new ArrayList<>();
                for (EditBridgeParser.Block b : blocks) {
                    try {
                        Path p = EditBridgeFileOps.resolve(project, b.path);
                        if (Files.exists(p)) {
                            kept.add(b);
                        }
                    } catch (Exception ignored) {
                    }
                }
                appendLog("你选择了不创建新文件，已跳过 " + (blocks.size() - kept.size()) + " 个新文件");
                blocks = kept;
                if (blocks.isEmpty()) {
                    appendLog("没有需要改动的已有文件，本次什么都没写");
                    return;
                }
            }
        }

        List<EditBridgeParser.Block> finalBlocks = blocks;
        final boolean newApproved = approvedNew;
        appendLog("识别到 " + finalBlocks.size() + " 个文件，开始写入…");
        clearResults();

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<String[]> okFiles = new ArrayList<>();   // {路径, 备注}
            List<String[]> failures = new ArrayList<>();  // {路径, 原因}
            for (EditBridgeParser.Block block : finalBlocks) {
                try {
                    Path p = EditBridgeFileOps.resolve(project, block.path);
                    boolean existed = Files.exists(p);
                    boolean allowOverwrite = EditBridgeSettings.getInstance().d().allowOverwrite;
                    if (existed && !allowOverwrite) {
                        String appended = EditBridgeFileOps.append(project, block.path, block.content);
                        okFiles.add(new String[]{appended, "已有文件，追加在末尾"});
                    } else {
                        String written = EditBridgeFileOps.write(project, block.path, block.content,
                                true, newApproved, allowOverwrite);
                        okFiles.add(new String[]{written, existed ? "整篇覆盖（设置里开了）" : "新建"});
                    }
                } catch (Exception ex) {
                    failures.add(new String[]{block.path, String.valueOf(ex.getMessage())});
                }
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                for (String[] f : okFiles) {
                    appendResult(true, f[0], f[1]);
                    appendLog("✔ 已写入 " + f[0] + "（" + f[1] + "）");
                }
                for (String[] f : failures) {
                    appendResult(false, f[0], f[1]);
                    appendLog("✘ 失败 " + f[0] + " → " + f[1]);
                }
                String summary = "本次完成：" + okFiles.size() + " 成功"
                        + (failures.isEmpty() ? "" : " / " + failures.size() + " 失败");
                appendLog(summary);
                statusLabel.setText("<html><b style='color:" + (failures.isEmpty() ? "#2ea043" : "#d1242f") + "'>"
                        + summary + "</b></html>");
            });
        });
    }

    // ---------------- 结果列表 ----------------

    private void clearResults() {
        resultList.removeAll();
        resultList.revalidate();
        resultList.repaint();
    }

    /** 加一条结果；成功的那条整行可点，直接跳到编辑器里对应文件 */
    private void appendResult(boolean ok, String path, String note) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setBorder(JBUI.Borders.empty(3, 6));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, JBUI.scale(26)));

        JLabel mark = new JLabel(ok ? "✔" : "✘");
        mark.setForeground(ok ? OK_COLOR : FAIL_COLOR);
        mark.setFont(mark.getFont().deriveFont(Font.BOLD, JBUI.scale(13f)));

        JLabel name = new JLabel("<html><span style='color:#c9d1d9'>" + escape(path) + "</span></html>");
        name.setFont(new Font(Font.MONOSPACED, Font.PLAIN, JBUI.scale(12)));

        JLabel tail = new JLabel(note == null ? "" : note);
        tail.setForeground(new Color(0x8B, 0x94, 0x9E));
        tail.setFont(tail.getFont().deriveFont(Font.PLAIN, JBUI.scale(11f)));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.setOpaque(false);
        left.add(mark);
        left.add(name);
        row.add(left, BorderLayout.WEST);
        row.add(tail, BorderLayout.EAST);

        if (ok) {
            row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            row.setToolTipText("点击打开 " + path);
            row.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                    try {
                        EditBridgeContext.open(project, path);
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        resultList.add(row);
        resultList.revalidate();
        resultList.repaint();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---------------- 状态 ----------------

    private void startStatusTimer() {
        Timer timer = new Timer(2000, e -> refreshStatus());
        timer.setRepeats(true);
        timer.start();
    }

    private void refreshStatus() {
        if (EditBridgeServer.isRunning()) {
            long trust = EditBridgeGuard.trustRemainingSeconds();
            cancelTrust.setVisible(trust > 0);
            String trustText = trust > 0
                    ? " &nbsp;·&nbsp; <span style='color:#e3b341'>免问剩余 " + (trust / 60) + " 分 " + (trust % 60) + " 秒</span>"
                    : "";
            statusLabel.setText("<html><span style='color:#6b7280'>运行中 &nbsp;" + EditBridgeServer.url()
                    + " &nbsp;·&nbsp; " + escape(project.getName()) + "</span>" + trustText + "</html>");
        } else {
            statusLabel.setText("<html><b style='color:#d1242f'>服务未运行</b> &nbsp;<span style='color:#888'>点右侧“启动/重启”</span></html>");
        }
    }

    private void appendLog(String message) {
        String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        SwingUtilities.invokeLater(() -> {
            logArea.append("[" + time + "] " + message + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    @Override
    public void dispose() {
        EditBridgeServer.removeListener(logListener);
    }
}
