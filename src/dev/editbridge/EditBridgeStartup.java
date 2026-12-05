package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;

/**
 * 项目打开后自动把接口服务拉起来，AI 不必等用户手动点“启动”。
 * 2024 之后平台把 postStartupActivity 换成了 ProjectActivity（Kotlin 协程接口），
 * 这里用 Java 实现它的 execute 方法，返回值固定 Unit.INSTANCE。
 */
public class EditBridgeStartup implements ProjectActivity {

    @Override
    public Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        // 放到后台线程启动，避免阻塞 IDE 主线程
        ApplicationManager.getApplication().executeOnPooledThread(EditBridgeServer::start);
        // 剪贴板监听线程常驻，但只有设置里打开后才会真正动作
        EditBridgeClipboard.start();
        return Unit.INSTANCE;
    }
}
