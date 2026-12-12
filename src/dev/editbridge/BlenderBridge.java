package dev.editbridge;

import com.intellij.openapi.util.text.StringUtil;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 把请求转给 Blender 里的 EditBridge addon（127.0.0.1:9877）。
 * <p>
 * 这里刻意做得很薄：只负责拼 URL、带令牌、转发 body、把结果原样带回来。
 * 具体的命令白名单、场景操作都在 Blender 侧的 ops.py 里，Java 这边不重写一遍，
 * 免得两边规则不一致。
 */
public final class BlenderBridge {

    /** addon 监听的端口，和 blender-addon/editbridge_blender/bridge.py 里的 PORT 必须一致 */
    private static final int PORT = 9877;
    private static final String HOST = "127.0.0.1";

    /** 超时给得比较宽松：渲染一张 900×900 的图可能要十几秒 */
    private static final Duration TIMEOUT = Duration.ofSeconds(200);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private BlenderBridge() {
    }

    /** 令牌文件路径：和 addon 共用同一个文件，权限 600 */
    private static Path tokenFile() {
        return Path.of(System.getProperty("user.home"), ".editbridge", "blender_token");
    }

    /**
     * 读令牌。读不到就返回空串——调用方会因为 401 失败，而不是悄悄放行。
     */
    private static String token() {
        try {
            return Files.readString(tokenFile(), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Blender 那边在不在。
     * 注意：能 ping 通只代表 addon 的 HTTP 线程活着，不代表 Blender 正在前台跑场景。
     */
    public static boolean isUp() {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + PORT + "/ping"))
                    .timeout(Duration.ofSeconds(3))
                    .header("X-EditBridge-Token", token())
                    .GET()
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.statusCode() == 200 && resp.body().contains("\"ok\": true");
        } catch (Exception e) {
            return false;
        }
    }

    /** GET 一个路径，失败时返回一段 JSON 错误串而不是 null，前端好处理 */
    public static String get(String path) {
        return send("GET", path, null);
    }

    /** POST 一个路径，body 原样转发 */
    public static String post(String path, String body) {
        return send("POST", path, body);
    }

    private static String send(String method, String path, String body) {
        String url = "http://" + HOST + ":" + PORT + path;
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("X-EditBridge-Token", token())
                    .header("Content-Type", "application/json");
            if ("GET".equals(method)) {
                b.GET();
            } else {
                b.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
            }
            HttpResponse<String> resp = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.body();
        } catch (java.net.ConnectException e) {
            return "{\"ok\":false,\"error\":\"连不上 Blender（9877 没开），先在 Blender 里启用 EditBridge 面板\"}";
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + ": " + StringUtil.notNullize(e.getMessage());
            return "{\"ok\":false,\"error\":\"" + msg.replace("\"", "'") + "\"}";
        }
    }
}
