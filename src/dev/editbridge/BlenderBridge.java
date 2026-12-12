package dev.editbridge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

/**
 * 把命令转发给本机的 Blender 插件（127.0.0.1:9877）。
 *
 * 为什么要有这一层：浏览器扩展和 IDE 都不该直接连 Blender。
 * 统一走 EditBridge 的端口，鉴权、日志、超时都在一个地方管。
 *
 * 令牌放在 ~/.editbridge/blender_token，和 Blender 插件共用同一个文件：
 * 插件第一次启动时生成，IDE 只读不写。两边都不用配置。
 */
public final class BlenderBridge {

    public static final int PORT = 9877;

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private BlenderBridge() {
    }

    /** 读共用的令牌；读不到就返回空串，后面请求会被 Blender 拒绝（401）。 */
    public static String token() {
        Path p = Paths.get(System.getProperty("user.home"), ".editbridge", "blender_token");
        try {
            if (Files.exists(p)) {
                return Files.readString(p, StandardCharsets.UTF_8).trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** Blender 那边是否在跑；顺带把版本信息带回来。 */
    public static boolean isUp() {
        String body = get("/ping", 2);
        return body != null && body.contains("\"ok\": true");
    }

    public static String get(String path, int timeoutSeconds) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + PORT + path))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("X-EditBridge-Token", token())
                    .GET()
                    .build();
            HttpResponse<String> resp = CLIENT.send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.body();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":" + MiniJson.quote("连不上 Blender：" + t.getMessage()) + "}";
        }
    }

    public static String post(String path, String json, int timeoutSeconds) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + PORT + path))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("X-EditBridge-Token", token())
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = CLIENT.send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return resp.body();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":" + MiniJson.quote("连不上 Blender：" + t.getMessage()) + "}";
        }
    }
}
