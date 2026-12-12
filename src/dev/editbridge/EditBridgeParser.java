package dev.editbridge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 AI 回帖里的“文件块”。
 * 支持三种写法，三种都能被识别：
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
 *
 * 3) Markdown 代码块 + 上一行写文件名（ChatGPT / Claude 最常见的写法）
 *    **src/main.cpp**
 *    ```cpp
 *    ...代码...
 *    ```
 *    上一行认得的写法：`src/main.cpp`、`**src/main.cpp**`、`### src/main.cpp`、
 *    `文件：src/main.cpp`、`File: src/main.cpp`、`// path: src/main.cpp`、`main.cpp:` 等。
 *
 * 认不出来路径的代码块不会被丢弃：parseBlocks() 会把它交出去（path 为 null），
 * 由调用方决定是忽略，还是弹框让用户手填一个路径。
 */
final class EditBridgeParser {

    /** <<<FILE: 路径>>> */
    private static final Pattern OPEN_TAG = Pattern.compile("^\\s*<<<\\s*FILE\\s*[:：]?\\s*(.+?)\\s*>>>\\s*$");
    /** <<<END>>> */
    private static final Pattern CLOSE_TAG = Pattern.compile("^\\s*<<<\\s*END\\s*>>>\\s*$");
    /** ``` 开头的围栏行 */
    private static final Pattern FENCE = Pattern.compile("^\\s*```(.*)$");

    /** 看起来像源码相对路径：允许字母数字 / . _ - + 和斜杠 */
    private static final Pattern PATH_SHAPE = Pattern.compile("^[A-Za-z0-9_\\-./+]+$");
    /** 末尾的文件名要带扩展名，1~8 位字母数字 */
    private static final Pattern HAS_EXT = Pattern.compile(".*\\.[A-Za-z0-9]{1,8}$");

    /** 代码块首行的路径注释：// path: xxx、# file: xxx、<!-- path: xxx --> */
    private static final Pattern PATH_COMMENT = Pattern.compile(
            "^(//+|#+|<!--|/\\*+)\\s*(path|file|filename|文件|路径)\\s*[:：]\\s*(.+?)\\s*(-->|\\*/)?$",
            Pattern.CASE_INSENSITIVE);

    /** 路径前面常见的“标签”，识别时先摘掉 */
    private static final Pattern LABEL_PREFIX = Pattern.compile(
            "^(文件名|文件|路径|代码|新建|filename|file|path|name)\\s*[:：]\\s*", Pattern.CASE_INSENSITIVE);

    /** 一个文件块：路径可能为 null（认不出来的时候） */
    static class Block {
        final String path;
        final String content;
        /** 围栏里写的语言，例如 cpp、python；没写就是空串 */
        final String lang;

        Block(String path, String content) {
            this(path, content, "");
        }

        Block(String path, String content, String lang) {
            this.path = path;
            this.content = content;
            this.lang = lang == null ? "" : lang;
        }
    }

    private EditBridgeParser() {
    }

    /** 只要带路径的块（HTTP 接口、面板写入用它） */
    static List<Block> parse(String text) {
        List<Block> all = parseBlocks(text);
        List<Block> result = new ArrayList<>();
        for (Block b : all) {
            if (b.path != null) {
                result.add(b);
            }
        }
        return result;
    }

    /**
     * 剪贴板专用入口：先按普通代码块解析；如果整段里一个块都没有，
     * 再看看整段是不是“裸代码”。
     *
     * 为什么需要这一步：ChatGPT / Claude / DeepSeek 网页上的「复制代码」按钮，
     * 复制出来的是纯代码本身——没有 ``` 围栏，也没有上面那行文件名。
     * 0.1.3 只认带围栏的块，所以这种最常见的复制方式会被静默丢掉（实测已复现）。
     * 现在整段当代码时也能接住：路径留空，交给调用方弹框问用户。
     */
    static List<Block> parseClipboard(String text) {
        List<Block> blocks = parseBlocks(text);
        if (!blocks.isEmpty() || text == null) {
            return blocks;
        }
        String body = text.replace("\r\n", "\n").trim();
        if (body.isEmpty()) {
            return blocks;
        }
        // 门槛比普通代码块严一点：至少两行，或者长度够长，并且确实带代码特征。
        // 复制一段聊天、一段日志、一条新闻，都不会进这里。
        int nonEmpty = 0;
        for (String l : body.split("\n", -1)) {
            if (!l.trim().isEmpty()) {
                nonEmpty++;
            }
        }
        if (nonEmpty < 2 && body.length() < 30) {
            return blocks;
        }
        if (!looksLikeCode(body) || !looksLikeBareCode(body)) {
            return blocks;
        }
        blocks.add(new Block(null, body, guessLang(body)));
        return blocks;
    }

    /**
     * 裸代码的“证据”够不够硬。
     * 只看分号、冒号太松了，一段带时间戳的日志也能凑齐，所以这里数“像代码的行”：
     * 行尾是 ; { } 的，或者以常见语句开头（#include、def、class、public、return…）。
     * 至少两行像代码才当裸代码处理，否则宁可不响应。
     */
    private static boolean looksLikeBareCode(String body) {
        String[] codeStarts = {"#include", "#define", "#pragma", "import ", "from ", "def ", "class ",
                "package ", "public ", "private ", "protected ", "using ", "namespace ", "function ",
                "const ", "let ", "var ", "return ", "if ", "for ", "while ", "switch ", "std::",
                "print(", "console.", "//", "/*", "<html", "<!DOCTYPE", "#!", "@", "fn ", "impl "};
        int signal = 0;
        int nonEmpty = 0;
        for (String raw : body.split("\n", -1)) {
            String t = raw.trim();
            if (t.isEmpty()) {
                continue;
            }
            nonEmpty++;
            boolean tail = t.endsWith(";") || t.endsWith("{") || t.endsWith("}");
            boolean head = false;
            for (String s : codeStarts) {
                if (t.startsWith(s)) {
                    head = true;
                    break;
                }
            }
            if (tail || head) {
                signal++;
            }
        }
        return signal >= 2 || (signal >= 1 && nonEmpty >= 3);
    }

    /** 裸代码猜语言：只用来预填手填框里的文件名，猜错用户还能改 */
    private static String guessLang(String code) {
        if (code.contains("#include")) {
            return code.contains("std::") || code.contains("iostream") ? "cpp" : "c";
        }
        if (code.contains("public class") || code.contains("public static void main")) {
            return "java";
        }
        if (code.contains("def ") || (code.contains("import ") && code.contains(":\n"))) {
            return "python";
        }
        if (code.contains("function ") || code.contains("=>") || code.contains("console.log")) {
            return "javascript";
        }
        if (code.contains("fn ") && code.contains("let mut")) {
            return "rust";
        }
        if (code.contains("package main")) {
            return "go";
        }
        if (code.contains("<html") || code.contains("<!DOCTYPE")) {
            return "html";
        }
        // 认不出来就按 C++ 预填，跟 guessPath 的默认口径保持一致
        return "cpp";
    }

    /** 所有代码块，路径认不出来就是 null */
    static List<Block> parseBlocks(String text) {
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
                result.add(new Block(path, trimTrailingNewline(sb.toString()), ""));
                continue;
            }

            // 形式二 / 三：``` 围栏
            Matcher fence = FENCE.matcher(line);
            if (fence.matches()) {
                String info = fence.group(1).trim();
                String lang = languageOf(info);
                String path = pathFromFenceInfo(info);
                int openIndex = i;   // 记住围栏开头那一行，往上找文件名时从这里开始
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    sb.append(lines[i]).append('\n');
                    i++;
                }
                String content = trimTrailingNewline(sb.toString());
                // 围栏里没写路径，先看代码块第一行有没有 // path: xxx 这种注释
                if (path == null) {
                    String[] hit = extractPathComment(content);
                    if (hit != null) {
                        path = hit[0];
                        content = hit[1];
                    }
                }
                // 还没有，就往上看几行：AI 经常把文件名单独写在代码块上面
                if (path == null) {
                    path = pathFromPreviousLines(lines, openIndex, content);
                }
                result.add(new Block(path, content, lang));
            }
        }
        return result;
    }

    /** 从 "cpp path=src/a.cpp" 里抠出路径；只写了语言就返回 null */
    private static String pathFromFenceInfo(String info) {
        if (info.isEmpty()) {
            return null;
        }
        for (String token : info.split("\\s+")) {
            String t = token.trim();
            if (t.startsWith("path=") || t.startsWith("file=")) {
                String p = cleanCandidate(t.substring(t.indexOf('=') + 1));
                return isLikelyPath(p) ? p : null;
            }
            if (t.contains("/") || t.contains(".")) {
                if (t.startsWith("language-")) {
                    continue;
                }
                String p = cleanCandidate(t);
                if (isLikelyPath(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    /** 围栏里的语言标记，例如 ```cpp 的 cpp */
    private static String languageOf(String info) {
        if (info.isEmpty()) {
            return "";
        }
        String first = info.split("\\s+")[0];
        if (first.startsWith("path=") || first.startsWith("file=")) {
            return "";
        }
        return first.replace("language-", "").toLowerCase();
    }

    /**
     * 往上找 3 行，看有没有单独一行的文件名。
     * 要求代码块本身够像代码（至少 2 行非空），否则不动——防止复制一段普通聊天就弹框。
     */
    /**
     * 代码块第一行的注释里写路径，例如：
     *   // path: src/main.cpp
     *   # file: tools/run.py
     *   <!-- path: index.html -->
     * 命中时把这一行从正文里摘掉（它是元信息，不是代码），返回 {路径, 新正文}。
     */
    private static String[] extractPathComment(String content) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        String[] ls = content.split("\n", -1);
        int idx = -1;
        for (int i = 0; i < ls.length && i < 3; i++) {
            if (ls[i].trim().isEmpty()) {
                continue;
            }
            idx = i;
            break;
        }
        if (idx < 0) {
            return null;
        }
        String line = ls[idx].trim();
        Matcher m = PATH_COMMENT.matcher(line);
        if (!m.matches()) {
            return null;
        }
        String p = cleanCandidate(m.group(3));
        if (!isLikelyPath(p)) {
            return null;
        }
        StringBuilder rest = new StringBuilder();
        for (int i = 0; i < ls.length; i++) {
            if (i == idx) {
                continue;
            }
            rest.append(ls[i]).append('\n');
        }
        return new String[]{p, trimTrailingNewline(rest.toString()).trim()};
    }

    private static String pathFromPreviousLines(String[] lines, int openIndex, String content) {
        if (content == null || content.trim().isEmpty()) {
            return null;
        }
        // openIndex 指向开头那行 ```，从它上面一行开始往上找，最多看 3 行非空行
        int checked = 0;
        for (int j = openIndex - 1; j >= 0 && j > openIndex - 20; j--) {
            String raw = lines[j].trim();
            if (raw.isEmpty()) {
                continue;
            }
            if (raw.startsWith("```")) {
                break;   // 撞到上一个代码块的围栏，别再往前找
            }
            checked++;
            String p = cleanCandidate(raw);
            if (isLikelyPath(p) && (isMarkerLine(raw) || looksLikeCode(content))) {
                return p;
            }
            if (checked >= 3) {
                break;
            }
        }
        return null;
    }

    /** 这一行看着就像“文件名标注”而不是随便一句话 */
    private static boolean isMarkerLine(String raw) {
        String t = raw.trim();
        if (t.startsWith("**") || t.startsWith("#") || t.startsWith("`")
                || t.startsWith("//") || t.startsWith("<!--") || t.startsWith(">")) {
            return true;
        }
        return LABEL_PREFIX.matcher(t).find();
    }

    /** 把 "**src/main.cpp**"、"文件：src/main.cpp"、"// path: a/b.h" 洗成 "src/main.cpp" */
    private static String cleanCandidate(String raw) {
        String s = raw;
        // 去掉行首的 markdown 装饰和注释符
        s = s.replaceAll("^[#>*\\-+\\s]+", "");
        s = s.replaceAll("^//+\\s*", "");
        s = s.replaceAll("^/\\*+\\s*", "");
        s = s.replaceAll("\\*+/\\s*$", "");
        // 去掉标签前缀，例如“文件：”
        s = LABEL_PREFIX.matcher(s).replaceFirst("");
        // 去掉包裹的星号、反引号、引号、尖括号
        s = s.replaceAll("[`*\"'<>]", "").trim();
        // “src/main.cpp:”这种尾巴冒号
        s = s.replaceAll("[:：,，;；]+$", "").trim();
        // 只看第一个空格前的词（“src/main.cpp 新建”这类）
        int sp = s.indexOf(' ');
        if (sp > 0) {
            String head = s.substring(0, sp);
            if (isLikelyPath(head)) {
                return head;
            }
        }
        return s;
    }

    /** 给外部（手填路径的输入框）用的校验入口 */
    static boolean looksLikePath(String s) {
        return isLikelyPath(cleanCandidate(s == null ? "" : s));
    }

    /** 判断一个字符串像不像项目内的相对源码路径 */
    private static boolean isLikelyPath(String s) {
        if (s == null) {
            return false;
        }
        String p = s.trim();
        if (p.isEmpty() || p.length() > 200) {
            return false;
        }
        if (p.contains("://") || p.startsWith("/") || p.startsWith("~")) {
            return false;           // 网址、绝对路径一律不认
        }
        if (p.contains("..") || p.contains(" ")) {
            return false;
        }
        if (!PATH_SHAPE.matcher(p).matches()) {
            return false;
        }
        if (!HAS_EXT.matcher(p).matches()) {
            return false;           // 没有扩展名的不当文件
        }
        // 排除 “例如”、“等等”这类只有 ASCII 以外字符的情况已被 PATH_SHAPE 挡住
        String ext = p.substring(p.lastIndexOf('.') + 1);
        return !ext.isEmpty();
    }

    /** 代码块够不够像代码：至少两行非空（或够长），并且含有一点代码特征 */
    private static boolean looksLikeCode(String content) {
        if (content == null) {
            return false;
        }
        String[] ls = content.split("\n", -1);
        int nonEmpty = 0;
        for (String l : ls) {
            if (!l.trim().isEmpty()) {
                nonEmpty++;
            }
        }
        if (nonEmpty < 2 && content.trim().length() < 30) {
            return false;
        }
        String c = content;
        return c.contains(";") || c.contains("{") || c.contains("}") || c.contains("(")
                || c.contains("=") || c.contains("#") || c.contains(":") || c.contains("<");
    }

    /** 根据围栏语言给一个默认文件名，手填路径时预填用 */
    static String guessPath(String lang) {
        String l = lang == null ? "" : lang.toLowerCase();
        switch (l) {
            case "python":
            case "py":
                return "src/snippet.py";
            case "java":
                return "src/Main.java";
            case "javascript":
            case "js":
                return "src/snippet.js";
            case "typescript":
            case "ts":
                return "src/snippet.ts";
            case "html":
                return "index.html";
            case "css":
                return "style.css";
            case "json":
                return "data.json";
            case "bash":
            case "sh":
            case "shell":
                return "script.sh";
            case "c":
                return "src/snippet.c";
            case "csharp":
            case "cs":
                return "src/Snippet.cs";
            case "rust":
            case "rs":
                return "src/main.rs";
            case "go":
                return "main.go";
            case "cmake":
                return "CMakeLists.txt";
            case "xml":
                return "data.xml";
            case "yaml":
            case "yml":
                return "data.yaml";
            default:
                // 绝大多数 C++ 场景，默认给 cpp
                return "src/snippet.cpp";
        }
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
