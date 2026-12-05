package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * EditBridge 的持久化配置。
 * 数据保存在 IDE 配置目录下的 editbridge.xml 里，重启后不丢。
 */
@State(name = "EditBridgeSettings", storages = @Storage("editbridge.xml"))
public class EditBridgeSettings implements PersistentStateComponent<EditBridgeSettings.Data> {

    /** 真正被序列化的数据结构：只放 public 字段，平台会自动读写。 */
    public static class Data {
        /** 监听端口 */
        public int port = 7788;
        /** 写文件后是否自动在编辑器打开 */
        public boolean autoOpen = true;
        /** 打开时是否逐字展开（字幕式动画） */
        public boolean typewriter = true;
        /** 新建文件前必须弹窗询问（默认开启，安全底线） */
        public boolean confirmNewFiles = true;

        /** 是否允许整文件覆盖。默认关，AI 接口永远不许覆盖，只有面板手动操作才可能打开 */
        public boolean allowOverwrite = false;
        /** 是否要求请求携带令牌 */
        public boolean requireToken = false;
        /** 访问令牌 */
        public String token = "";
        /** 是否允许写到项目目录之外 */
        public boolean allowOutsideProject = false;

        /**
         * 用系统原生确认框代替自绘卡片。
         * 自绘卡片是按 macOS 做的，Windows / Linux 上外观和层叠细节不可控，
         * 所以默认在非 macOS 上走原生框，保证“能用”优先。
         */
        public boolean nativeDialog = !System.getProperty("os.name", "").toLowerCase().contains("mac");

        /**
         * 监听剪贴板：网页版 AI 复制出来的代码块自动进项目。
         * 默认关闭——它会替用户盯着剪贴板，属于需要用户明确点头的能力。
         */
        public boolean clipboardWatch = false;

        /**
         * 剪贴板里的代码块没写路径时，是否弹输入框让用户手填。
         * 默认开启：ChatGPT / Claude 的「复制代码」按钮经常不带文件名，
         * 直接丢掉太浪费，问一句更实在。关掉后这类代码块一律静默跳过。
         */
        public boolean promptMissingPath = true;
    }

    private Data data = new Data();

    public static EditBridgeSettings getInstance() {
        return ApplicationManager.getApplication().getService(EditBridgeSettings.class);
    }

    @Nullable
    @Override
    public Data getState() {
        return data;
    }

    @Override
    public void loadState(@NotNull Data state) {
        data = state;
        // 第一次运行时生成一个随机令牌
        if (data.token == null || data.token.isEmpty()) {
            data.token = EditBridgeServer.randomToken();
        }
    }

    public Data d() {
        return data;
    }
}
