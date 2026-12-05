package dev.editbridge;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

/**
 * 把 EditBridgePanel 塞进 IDE 右侧的 “EditBridge” 工具窗口。
 */
public class EditBridgeToolWindowFactory implements ToolWindowFactory {

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        EditBridgePanel panel = new EditBridgePanel(project);
        Content content = ContentFactory.getInstance().createContent(panel, "", false);
        Disposer.register(content, panel);
        toolWindow.getContentManager().addContent(content);

        // 打开面板时顺手确保服务在跑
        if (!EditBridgeServer.isRunning()) {
            EditBridgeServer.start();
        }
    }
}
