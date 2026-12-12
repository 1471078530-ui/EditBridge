package dev.editbridge;

import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * EditBridge 的本地接口服务：只监听 127.0.0.1，外部网络访问不到。
 * 任何 AI（豆包 / ChatGPT / Claude / DeepSeek）只要能发 HTTP 请求，就能通过它往项目里写文件。
 */
public final class EditBridgeServer {

    private static final Logger LOG = Logger.getInstance(EditBridgeServer.class);

    private static HttpServer server;
    private static int runningPort = -1;

    /** 面板里显示日志用；谁想听就注册一个监听器 */
    private static final List<Consumer<String>> LISTENERS = new CopyOnWriteArrayList<>();

    private EditBridgeServer() {
    }

    public static void addListener(Consumer<String> listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Consumer<String> listener) {
        LISTENERS.remove(listener);
    }

    static void log(String message) {
        LOG.info(message);
        for (Consumer<String> l : LISTENERS) {
            try {
                l.accept(message);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 真实版本号，从 plugin.xml 里读。
     * 以前这里写死 "0.1.0"，装了新版本 /ping 还回旧号，用户会以为装错了，所以改成动态读。
     */
    static String version() {
        try {
            IdeaPluginDescriptor d = PluginManagerCore.getPlugin(PluginId.getId("dev.editbridge.bridge"));
            if (d != null && d.getVersion() != null && !d.getVersion().isEmpty()) {
                return d.getVersion();
            }
        } catch (Throwable t) {
            LOG.warn("读取插件版本失败", t);
        }
        return "unknown";
    }

    static String randomToken() {
        byte[] bytes = new byte[8];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static boolean isRunning() {
        return server != null;
    }

    public static int getPort() {
        return runningPort;
    }

    /** 启动服务；端口被占用时自动往后找 10 个端口 */
    public static synchronized String start() {
        if (server != null) {
            return "已在运行：" + url();
        }
        int wanted = EditBridgeSettings.getInstance().d().port;
        IOException lastError = null;
        for (int i = 0; i < 10; i++) {
            int tryPort = wanted + i;
            try {
                HttpServer candidate = HttpServer.create(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), tryPort), 0);
                candidate.createContext("/", new RootHandler());
                candidate.setExecutor(Executors.newFixedThreadPool(4));
                candidate.start();
                server = candidate;
                runningPort = tryPort;
                if (tryPort != wanted) {
                    EditBridgeSettings.getInstance().d().port = tryPort;
                }
                log("服务已启动：" + url());
                return "已启动：" + url();
            } catch (IOException e) {
                lastError = e;
            }
        }
        String msg = "启动失败：" + (lastError == null ? "未知错误" : lastError.getMessage());
        log(msg);
        return msg;
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
            runningPort = -1;
            log("服务已停止");
        }
    }

    public static synchronized String restart() {
        stop();
        return start();
    }

    public static String url() {
        return "http://127.0.0.1:" + runningPort;
    }

    // ---------------- 请求处理 ----------------

    private static class RootHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            try {
                // 先处理 CORS：只有浏览器扩展能拿到跨域许可，普通网页永远拿不到
                boolean fromExtension = prepareCors(ex);

                // 预检请求：扩展放行，其他来源一律 403
                if ("OPTIONS".equalsIgnoreCase(method)) {
                    if (!fromExtension) {
                        send(ex, 403, "{\"ok\":false,\"error\":\"只接受浏览器扩展的跨域请求\"}");
                        return;
                    }
                    ex.sendResponseHeaders(204, -1);
                    return;
                }

                // 来自浏览器的请求，不管用户有没有打开「要求令牌」，都必须带对令牌
                if (!checkToken(ex, fromExtension)) {
                    send(ex, 401, "{\"ok\":false,\"error\":\"令牌错误，请带上 X-EditBridge-Token 请求头\"}");
                    return;
                }

                if (path.equals("/") || path.equals("/index.html")) {
                    send(ex, 200, helpHtml(), "text/html; charset=utf-8");
                    return;
                }
                if (path.equals("/ping")) {
                    send(ex, 200, "{\"ok\":true,\"name\":\"EditBridge\",\"version\":\"" + version() + "\",\"port\":" + runningPort
                            + ",\"projects\":" + projectsJson() + "}");
                    return;
                }
                if (path.equals("/projects")) {
                    send(ex, 200, "{\"ok\":true,\"projects\":" + projectsJson() + "}");
                    return;
                }

                if (path.equals("/write") && method.equalsIgnoreCase("POST")) {
                    Map<?, ?> body = readJson(ex);
                    String projectName = MiniJson.str(body, "project", "");
                    String rel = MiniJson.str(body, "path", "");
                    String content = MiniJson.str(body, "content", "");
                    boolean open = MiniJson.bool(body, "open", true);
                    Project project = EditBridgeFileOps.findProject(projectName);
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    // mode=append：已有文件要接着写就走追加，符合「不许推翻重写」的规则
                    String mode = MiniJson.str(body, "mode", "auto");
                    if ("append".equalsIgnoreCase(mode)) {
                        String appended = EditBridgeFileOps.append(project, rel, content);
                        log((fromExtension ? "浏览器扩展追加 " : "追加 ") + appended + "（" + content.length() + " 字符）");
                        send(ex, 200, "{\"ok\":true,\"file\":" + MiniJson.quote(appended)
                                + ",\"chars\":" + content.length() + ",\"mode\":\"append\"}");
                        return;
                    }
                    String written;
                    try {
                        written = EditBridgeFileOps.write(project, rel, content, open);
                    } catch (java.io.IOException ioEx) {
                        // 已有文件想被整篇替换：拒绝，并告诉 AI 正确做法
                        send(ex, 409, "{\"ok\":false,\"error\":" + MiniJson.quote(ioEx.getMessage())
                                + ",\"hint\":\"改已有文件请用 POST /edit（old/new 精确替换某一段），要加新代码用 /append；不要整篇重发\"}");
                        return;
                    }
                    log((fromExtension ? "浏览器扩展写入 " : "写入 ") + written + "（" + content.length() + " 字符）");
                    send(ex, 200, "{\"ok\":true,\"file\":" + MiniJson.quote(written)
                            + ",\"chars\":" + content.length() + "}");
                    return;
                }

                if (path.equals("/edit") && method.equalsIgnoreCase("POST")) {
                    Map<?, ?> body = readJson(ex);
                    Project project = EditBridgeFileOps.findProject(MiniJson.str(body, "project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    String rel = MiniJson.str(body, "path", "");
                    String oldText = MiniJson.str(body, "old", "");
                    String newText = MiniJson.str(body, "new", "");
                    boolean all = MiniJson.bool(body, "all", false);
                    try {
                        int n = EditBridgeFileOps.edit(project, rel, oldText, newText, all);
                        log("改动 " + rel + "（替换 " + n + " 处，-" + oldText.length() + " +" + newText.length() + " 字符）");
                        send(ex, 200, "{\"ok\":true,\"file\":" + MiniJson.quote(rel)
                                + ",\"replaced\":" + n + ",\"mode\":\"edit\"}");
                    } catch (java.io.IOException ioEx) {
                        send(ex, 409, "{\"ok\":false,\"error\":" + MiniJson.quote(ioEx.getMessage()) + "}");
                    }
                    return;
                }

                // BLENDER-001：只检测，不连接。没有装也返回 200 + NOT_FOUND，不让调用方拿到异常
                if (path.equals("/blender/status")) {
                    // 只读接口，只认 GET。POST / PUT / DELETE 一律 405，并用 Allow 头告知允许的方法
                    if (!"GET".equalsIgnoreCase(method)) {
                        ex.getResponseHeaders().set("Allow", "GET");
                        send(ex, 405, "{\"ok\":false,\"error\":\"/blender/status 只接受 GET\"}");
                        return;
                    }
                    send(ex, 200, BlenderDetector.json(query(ex).getOrDefault("path", "")));
                    return;
                }

                if (path.equals("/blender/ping")) {
                    if (!"GET".equalsIgnoreCase(method)) {
                        ex.getResponseHeaders().set("Allow", "GET");
                        send(ex, 405, "{\"ok\":false,\"error\":\"/blender/ping 只接受 GET\"}");
                        return;
                    }
                    send(ex, 200, BlenderBridge.get("/ping", 3));
                    return;
                }

                // 把建模命令转给 Blender。浮层在这里出现，人在 IDE 里也能看到进度。
                if (path.equals("/blender/exec")) {
                    if (!"POST".equalsIgnoreCase(method)) {
                        ex.getResponseHeaders().set("Allow", "POST");
                        send(ex, 405, "{\"ok\":false,\"error\":\"/blender/exec 只接受 POST\"}");
                        return;
                    }
                    String raw = body(ex);
                    Map<?, ?> b;
                    try {
                        Object parsed = MiniJson.parse(raw);
                        if (!(parsed instanceof Map)) {
                            throw new IllegalArgumentException("不是对象");
                        }
                        b = (Map<?, ?>) parsed;
                    } catch (Throwable t) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"请求体不是合法 JSON 对象\"}");
                        return;
                    }
                    String cmd = MiniJson.str(b, "cmd", "");
                    boolean last = MiniJson.bool(b, "final", false);
                    Project project = EditBridgeFileOps.findProject(MiniJson.str(b, "project", ""));

                    // 浮层要在 UI 线程建，但请求线程不能等太久；先挂上去再转发
                    final java.util.concurrent.atomic.AtomicReference<EditBridgeOverlay> ref =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    if (project != null) {
                        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(() -> {
                            try {
                                com.intellij.openapi.editor.Editor editor =
                                        com.intellij.openapi.fileEditor.FileEditorManager
                                                .getInstance(project).getSelectedTextEditor();
                                ref.set(EditBridgeOverlay.show(editor, "AI 正在生成 3D 模型",
                                        cmd + " · " + project.getName()));
                            } catch (Throwable ignored) {
                            }
                        });
                        try {
                            Thread.sleep(250);
                        } catch (InterruptedException ignored) {
                        }
                    }

                    log("转发 Blender 命令 " + cmd);
                    String resp = BlenderBridge.post("/exec", raw, 200);
                    final boolean ok = resp != null && resp.contains("\"ok\": true");
                    EditBridgeOverlay ov = ref.get();
                    if (ov != null) {
                        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(() -> {
                            if (last) {
                                ov.finish(ok ? "生成完成" : "生成失败");
                            } else {
                                ov.setProgress(0.55);
                            }
                        });
                    }
                    send(ex, 200, resp == null ? "{\"ok\":false,\"error\":\"空响应\"}" : resp);
                    return;
                }

                if (path.equals("/context")) {
                    Map<String, String> q = query(ex);
                    Project project = EditBridgeFileOps.findProject(q.getOrDefault("project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    boolean withTree = !"0".equals(q.getOrDefault("tree", "1"));
                    send(ex, 200, EditBridgeContext.json(project, withTree));
                    return;
                }

                if (path.equals("/lines")) {
                    Map<String, String> q = query(ex);
                    Project project = EditBridgeFileOps.findProject(q.getOrDefault("project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    int from = 1;
                    int to = 0;
                    try {
                        from = Integer.parseInt(q.getOrDefault("from", "1"));
                        to = Integer.parseInt(q.getOrDefault("to", "0"));
                    } catch (Exception ignored) {
                    }
                    String text = EditBridgeContext.lines(project, q.getOrDefault("path", ""), from, to);
                    send(ex, 200, "{\"ok\":true,\"lines\":" + MiniJson.quote(text) + "}");
                    return;
                }

                if (path.equals("/open") && method.equalsIgnoreCase("POST")) {
                    Map<?, ?> body = readJson(ex);
                    Project project = EditBridgeFileOps.findProject(MiniJson.str(body, "project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    EditBridgeContext.open(project, MiniJson.str(body, "path", ""));
                    send(ex, 200, "{\"ok\":true}");
                    return;
                }

                if (path.equals("/append") && method.equalsIgnoreCase("POST")) {
                    Map<?, ?> body = readJson(ex);
                    Project project = EditBridgeFileOps.findProject(MiniJson.str(body, "project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    String written = EditBridgeFileOps.append(project, MiniJson.str(body, "path", ""),
                            MiniJson.str(body, "content", ""));
                    log("追加 " + written);
                    send(ex, 200, "{\"ok\":true,\"file\":" + MiniJson.quote(written) + "}");
                    return;
                }

                if (path.equals("/mkdir") && method.equalsIgnoreCase("POST")) {
                    Map<?, ?> body = readJson(ex);
                    Project project = EditBridgeFileOps.findProject(MiniJson.str(body, "project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    EditBridgeFileOps.mkdir(project, MiniJson.str(body, "path", ""));
                    send(ex, 200, "{\"ok\":true}");
                    return;
                }

                if (path.equals("/read")) {
                    Map<String, String> q = query(ex);
                    Project project = EditBridgeFileOps.findProject(q.getOrDefault("project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    String content = EditBridgeFileOps.read(project, q.getOrDefault("path", ""));
                    send(ex, 200, "{\"ok\":true,\"content\":" + MiniJson.quote(content) + "}");
                    return;
                }

                if (path.equals("/tree")) {
                    Map<String, String> q = query(ex);
                    Project project = EditBridgeFileOps.findProject(q.getOrDefault("project", ""));
                    if (project == null) {
                        send(ex, 400, "{\"ok\":false,\"error\":\"没有打开的项目\"}");
                        return;
                    }
                    int depth = 2;
                    try {
                        depth = Integer.parseInt(q.getOrDefault("depth", "2"));
                    } catch (Exception ignored) {
                    }
                    String tree = EditBridgeFileOps.tree(project, q.getOrDefault("path", ""), depth);
                    send(ex, 200, "{\"ok\":true,\"tree\":" + MiniJson.quote(tree) + "}");
                    return;
                }

                send(ex, 404, "{\"ok\":false,\"error\":\"未知接口：" + path + "\"}");
            } catch (Exception e) {
                send(ex, 500, "{\"ok\":false,\"error\":" + MiniJson.quote(String.valueOf(e.getMessage())) + "}");
            } finally {
                ex.close();
            }
        }
    }

    /** 请求来自浏览器扩展吗（chrome-extension:// 或 moz-extension://） */
    private static boolean isExtensionOrigin(String origin) {
        return origin != null
                && (origin.startsWith("chrome-extension://") || origin.startsWith("moz-extension://"));
    }

    /**
     * 给浏览器扩展放开跨域。
     * 只回显扩展自己的 origin，普通网页（chatgpt.com 之类）永远拿不到这个头，
     * 所以即使有人在页面上写 fetch 也过不了浏览器那一关。
     *
     * @return 是否是扩展发来的请求
     */
    private static boolean prepareCors(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (!isExtensionOrigin(origin)) {
            return false;
        }
        com.sun.net.httpserver.Headers h = ex.getResponseHeaders();
        h.set("Access-Control-Allow-Origin", origin);
        h.set("Vary", "Origin");
        h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        h.set("Access-Control-Allow-Headers", "Content-Type, X-EditBridge-Token");
        // Chrome 从 https 页面访问本机回环地址时的第二道门槛（Private Network Access）
        h.set("Access-Control-Allow-Private-Network", "true");
        h.set("Access-Control-Max-Age", "600");
        return true;
    }

    /**
     * @param fromExtension 来自浏览器扩展的请求强制验令牌：浏览器那条路不能像本机命令行 AI 那样放开
     */
    private static boolean checkToken(HttpExchange ex, boolean fromExtension) {
        String expected = EditBridgeSettings.getInstance().d().token;
        if (!fromExtension && !EditBridgeSettings.getInstance().d().requireToken) {
            return true;
        }
        if (expected == null || expected.isEmpty()) {
            // 令牌还没生成过，等于谁都进不来；这个情况让用户去设置页点一次「重新生成」
            return false;
        }
        String given = ex.getRequestHeaders().getFirst("X-EditBridge-Token");
        if (given == null) {
            given = query(ex).get("token");
        }
        return expected.equals(given);
    }

    private static String projectsJson() {
        StringBuilder sb = new StringBuilder("[");
        List<String> names = EditBridgeFileOps.projectNames();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(MiniJson.quote(names.get(i)));
        }
        return sb.append(']').toString();
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<?, ?> readJson(HttpExchange ex) throws IOException {
        Object parsed = MiniJson.parse(body(ex));
        if (parsed instanceof Map) {
            return (Map<?, ?>) parsed;
        }
        throw new IOException("请求体不是合法 JSON");
    }

    private static Map<String, String> query(HttpExchange ex) {
        String raw = ex.getRequestURI().getRawQuery();
        return parseQuery(raw);
    }

    /** 给别的地方复用（工具窗口解析 URL 时也会用到） */
    static Map<String, String> parseQuery(String raw) {
        java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int idx = pair.indexOf('=');
            String k = idx < 0 ? pair : pair.substring(0, idx);
            String v = idx < 0 ? "" : pair.substring(idx + 1);
            map.put(URLDecoder.decode(k, StandardCharsets.UTF_8),
                    URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return map;
    }

    private static void send(HttpExchange ex, int code, String text) throws IOException {
        send(ex, code, text, "application/json; charset=utf-8");
    }

    private static void send(HttpExchange ex, int code, String text, String contentType) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String helpHtml() {
        return "<!doctype html><meta charset='utf-8'><title>EditBridge</title>"
                + "<body style='font:14px -apple-system,sans-serif;padding:32px;background:#111;color:#ddd'>"
                + "<h2 style='color:#7ee787'>EditBridge 已运行</h2>"
                + "<p>接口地址：<code>" + url() + "</code></p>"
                + "<pre style='background:#1b1b1b;padding:16px;border-radius:8px;overflow:auto'>"
                + "GET  /ping\n"
                + "GET  /projects\n"
                + "GET  /blender/status        检测本机 Blender（只检测，不连接）\n"
                + "GET  /blender/ping          看 Blender 插件是否在跑\n"
                + "POST /blender/exec          把建模命令转发给 Blender\n"
                + "GET  /tree?depth=2\n"
                + "GET  /read?path=src/main.cpp\n"
                + "POST /write    {\"path\":\"src/main.cpp\",\"content\":\"...\"}   仅用于新建文件\n"
                + "POST /append   {\"path\":\"src/main.cpp\",\"content\":\"...\"}   已有文件加代码\n"
                + "POST /edit     {\"path\":\"src/main.cpp\",\"old\":\"原文\",\"new\":\"新文\"}   改已有文件\n"
                + "GET  /context  当前打开的文件 + 选中代码 + 最近改动 + 目录树\n"
                + "GET  /lines?path=src/main.cpp&from=1&to=40\n"
                + "POST /open     {\"path\":\"src/main.cpp\"}"
                + "POST /mkdir    {\"path\":\"src/newfolder\"}"
                + "</pre>"
                + "<p style='color:#e3b341'>规则：已有内容的文件禁止整篇重写。"
                + "对已有文件发 /write 会返回 409，只能改用 /append 或加 \"mode\":\"append\"。</p>"
                + "</body>";
    }
}
