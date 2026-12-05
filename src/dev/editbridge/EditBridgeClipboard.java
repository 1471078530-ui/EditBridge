package dev.editbridge;

import com.intellij.openapi.project.Project;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * 剪贴板监听：网页版 AI 唯一的落地通道。
 *
 * 为什么需要它：ChatGPT / Claude / 豆包这些网页里的 JS 受 CSP 的 connect-src 白名单限制，
 * 永远发不出对 127.0.0.1 的请求（实测被浏览器直接拦掉）。所以网页 AI 想写文件，
 * 只能走“人把代码复制走”这一条路。这个类负责把这一步也自动化：
 * 用户点了网页上的「复制代码」，插件立刻收到，解析出文件、弹确认框、写进项目。
 *
 * 安全约束（沿用整个插件的底线）：
 *   1. 只处理剪贴板里的 Markdown 代码块（```…```）和 <<<FILE: xxx>>> 块，
 *      复制普通文字、日志、聊天记录一律忽略；这条规则天然挡掉绝大多数误触发。
 *      路径优先从围栏信息、代码块上一行（**src/main.cpp** 这类）里读；
 *      实在没有，就在设置允许时弹一个小输入框让用户手填，绝不自行猜一个名字乱写。
 *   2. 新文件照样走 EditBridgeGuard.confirmCreate，不点 Allow 不落盘。
 *   3. 默认关闭，用户自己开。
 */
final class EditBridgeClipboard {

    /** 同一段内容只处理一次，避免定时轮询重复触发 */
    private static volatile String lastFingerprint = "";

    /** 轮询线程，只起一次 */
    private static volatile Thread worker;

    /** 剪贴板文本超过这个长度就不看，防止复制了个大文件卡住 */
    private static final int MAX_CHARS = 200_000;

    private EditBridgeClipboard() {
    }

    /** 由启动钩子调用；重复调用无副作用 */
    static void start() {
        if (worker != null && worker.isAlive()) {
            return;
        }
        Thread t = new Thread(EditBridgeClipboard::loop, "EditBridge-Clipboard");
        t.setDaemon(true);
        t.start();
        worker = t;
    }

    private static void loop() {
        // 800ms 轮询：够快，又不至于把 CPU 占住
        while (true) {
            try {
                Thread.sleep(800);
                if (!EditBridgeSettings.getInstance().d().clipboardWatch) {
                    continue;
                }
                String text = readClipboard();
                if (text == null || text.isEmpty() || text.length() > MAX_CHARS) {
                    continue;
                }
                String fingerprint = sha256(text);
                if (fingerprint.equals(lastFingerprint)) {
                    continue;
                }
                // 先记指纹再处理：即使后面写失败，也不会每 800ms 重试一次骚扰用户
                lastFingerprint = fingerprint;
                handle(text);
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable t) {
                // 剪贴板可能被别的程序占着、内容可能是图片，一律忽略，绝不让监听线程死掉
                EditBridgeServer.log("剪贴板读取失败：" + t);
            }
        }
    }

    private static String readClipboard() throws Exception {
        Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
        if (!cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            return null;
        }
        Object data = cb.getData(DataFlavor.stringFlavor);
        return data == null ? null : data.toString();
    }

    private static void handle(String text) {
        // parseClipboard 比 parseBlocks 多一条兜底：网页「复制代码」按钮给的是裸代码，
        // 没有 ``` 围栏、也没有路径行，整段就是这个文件的全部内容
        List<EditBridgeParser.Block> blocks = EditBridgeParser.parseClipboard(text);
        if (blocks.isEmpty()) {
            // 剪贴板里根本没有代码块，安静地忽略：用户只是在复制别的东西
            return;
        }
        Project project = EditBridgeFileOps.findProject("");
        if (project == null) {
            EditBridgeServer.log("剪贴板里发现了 " + blocks.size() + " 个代码块，但没有打开的项目，忽略");
            return;
        }

        // 先补路径：认不出来的块，按设置决定是问用户还是直接跳过
        List<EditBridgeParser.Block> ready = new ArrayList<>();
        boolean prompt = EditBridgeSettings.getInstance().d().promptMissingPath;
        for (EditBridgeParser.Block block : blocks) {
            if (block.path != null) {
                ready.add(block);
                continue;
            }
            if (!prompt) {
                EditBridgeServer.log("剪贴板里有一段代码没有路径，按设置直接跳过（" + block.content.length() + " 字符）");
                continue;
            }
            EditBridgeServer.log("剪贴板里有一段代码没有路径，弹框让用户手填（语言：" + block.lang + "）");
            String path = EditBridgeGuard.askPath(project, EditBridgeParser.guessPath(block.lang));
            if (path == null) {
                continue;
            }
            ready.add(new EditBridgeParser.Block(path, block.content, block.lang));
            EditBridgeServer.log("用户手填路径：" + path);
        }
        if (ready.isEmpty()) {
            return;
        }

        EditBridgeServer.log("剪贴板检测到 " + ready.size() + " 个待写入文件，开始询问");
        for (EditBridgeParser.Block block : ready) {
            try {
                String written = EditBridgeFileOps.write(project, block.path, block.content, true);
                EditBridgeServer.log("剪贴板写入 " + written + "（" + block.content.length() + " 字符）");
            } catch (Throwable t) {
                EditBridgeServer.log("剪贴板写入 " + block.path + " 失败：" + t.getMessage());
            }
        }
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            // 拿不到 SHA-256 就退化成长度+哈希码，够用来判重
            return s.length() + ":" + s.hashCode();
        }
    }
}