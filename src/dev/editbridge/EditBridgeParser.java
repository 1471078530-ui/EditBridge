package dev.editbridge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 AI 回帖里的“文件块”。
 * 支持两种写法，两种都能被识别：
 *
 * 1) EditBridge 原生标记
 *    <<<FILE: src/main.cpp>>>
 *    ...代码...
 *    <<<END>>>
 *
 * 2) Markdown 代码块 + 路径
 *    ```cpp path=src/main.cpp
 *    ...代码...
 *    ```
 */
final class EditBridgeParser {

    private static final Pattern OPEN_TAG = Pattern.compile("^\\s*<<<\\s*FILE\\s*[:：]?\\s*(.+?)\\s*>>>\\s*$");
    private static final Pattern CLOSE_TAG = Pattern.compile("^\\s*<<<\\s*END\\s*>>>\\s*$");
    private static final Pattern FENCE = Pattern.compile("^\\s*```(.*)$");

    static class Block {
        final String path;
        final String content;

        Block(String path, String content) {
            this.path = path;
            this.content = content;
        }
    }

    private EditBridgeParser() {
    }

    static List<Block> parse(String text) {
        List<Block> result = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return result;
        }
        String[] lines = text.split("\n", -1);

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];

            // 形式一：<<<FILE: 路径>>>
            Matcher open = OPEN_TAG.matcher(line);
            if (open.matches()) {
                String path = open.group(1).trim();
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < lines.length && !CLOSE_TAG.matcher(lines[i]).matches()) {
                    sb.append(lines[i]).append('\n');
                    i++;
                }
                result.add(new Block(path, trimTrailingNewline(sb.toString())));
                continue;
            }

            // 形式二：```lang path=xxx
            Matcher fence = FENCE.matcher(line);
            if (fence.matches()) {
                String info = fence.group(1).trim();
                String path = pathFromFenceInfo(info);
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    sb.append(lines[i]).append('\n');
                    i++;
                }
                if (path != null) {
                    result.add(new Block(path, trimTrailingNewline(sb.toString())));
                }
            }
        }
        return result;
    }

    /** 从 "cpp path=src/a.cpp" 或 "cpp src/a.cpp" 里抠出路径 */
    private static String pathFromFenceInfo(String info) {
        if (info.isEmpty()) {
            return null;
        }
        for (String token : info.split("\\s+")) {
            String t = token.trim();
            if (t.startsWith("path=") || t.startsWith("file=")) {
                return t.substring(t.indexOf('=') + 1).replace(":", "");
            }
            // 形如 src/main.cpp、main.cpp、a/b/c.h
            if (t.contains("/") || t.contains(".")) {
                if (t.startsWith("language-")) {
                    continue;
                }
                return t;
            }
        }
        return null;
    }

    private static String trimTrailingNewline(String s) {
        if (s.endsWith("\n")) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** 当前接口地址：服务在跑就用真实端口，没跑就用设置里的端口（端口可能被占用后漂移） */
    private static String endpoint() {
        int port = EditBridgeServer.getPort();
        if (port <= 0) {
            port = EditBridgeSettings.getInstance().d().port;
        }
        return "127.0.0.1:" + port;
    }

    /** 给 AI 的提示词模板，用户复制到任意 AI 对话框前面即可 */
    static String aiPrompt() {
        return "接下来请按 EditBridge 格式输出文件，方便我一次性写入 CLion 项目。\n\n"
                + "格式要求：每个文件一个块——\n\n"
                + "<<<FILE: 相对路径>>>\n"
                + "文件完整内容\n"
                + "<<<END>>>\n\n"
                + "规则：\n"
                + "1. 路径写相对项目根目录的位置，例如 src/main.cpp、include/vec.h。\n"
                + "2. 代码必须完整、可编译，不要写“此处省略”。\n"
                + "3. 除了这些文件块，不要输出其他解释文字。\n"
                + "4. 需要多个文件就连续输出多个块。\n"
                + "5. 绝对禁止自行新建用户没有明确要求的文件：不要加 build 脚本、配置、\n"
                + "   辅助头文件、demo、README 之类“你觉得需要”的东西，除非用户点名要。\n"
                + "6. 新建文件会在 IDE 里弹窗让用户确认，被拒绝的文件不会产生。\n"
                + "7. 已经有内容的文件绝对不许推翻重写：不要重发整个文件。要加新代码就在\n"
                + "   结尾接着写；要改某个函数，就只输出被改的那一段，并写明它原来的样子。\n"
                + "8. 如果我这边的 EditBridge 插件开着本地接口（" + endpoint() + "），你可以直接调：\n"
                + "   GET /context 看我当前打开的文件和选中代码；POST /edit 用 old/new 精确换\n"
                + "   掉某一段；POST /append 追加；POST /write 只在新建文件时用。\n";
    }
}
