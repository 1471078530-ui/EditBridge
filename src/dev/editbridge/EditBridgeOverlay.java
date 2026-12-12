package dev.editbridge;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;

/**
 * 编辑器里那块浮层卡片：进度条 + 一句状态。
 * <p>
 * 两条用途各不相同：
 * - 写文件时（{@link #show(Editor, String)}）只是告知「要动了」；
 * - 转发 Blender 时（{@link #show(Editor, String, String)}）带副标题，
 *   用来说明这条指令其实发给了谁（blender · cmd · 项目名）。
 * <p>
 * 完成时调 {@link #finish(String)}：标题和进度条一起变蓝、进度满格，
 * 1.4 秒后自己收起来，不需要用户点任何东西。
 */
public final class EditBridgeOverlay {

    /** 进行中的绿色，和剪贴板卡片保持一致 */
    private static final Color RUNNING = new Color(64, 190, 130);
    /** 完成态的蓝 */
    private static final Color DONE = new Color(59, 130, 246);

    private static final int CARD_WIDTH = 280;
    private static final int CARD_HEIGHT = 76;

    private final JWindow window;
    private final GlassCard card;

    private EditBridgeOverlay(JWindow window, GlassCard card) {
        this.window = window;
        this.card = card;
    }

    /** 单行卡片：写文件时的旧用法 */
    public static EditBridgeOverlay show(Editor editor, String title) {
        return show(editor, title, null);
    }

    /**
     * 带副标题的卡片。
     *
     * @param editor 当前编辑器，用来算卡片位置；可能在切换文件后已经失效
     * @param title  主标题，比如「AI 正在生成代码中」
     * @param detail 副标题，比如「blender · add_part · cleon_demo」；可以传 null
     */
    public static EditBridgeOverlay show(Editor editor, String title, String detail) {
        if (editor == null || editor.isDisposed()) {
            return null;
        }
        JWindow win = new JWindow();
        GlassCard card = new GlassCard(title, detail);
        win.setContentPane(card);
        win.setBackground(new Color(0, 0, 0, 0));

        // 卡片挂在编辑区正中偏下一点，避免压住光标所在行
        Point pt = editor.getContentComponent().getLocationOnScreen();
        Dimension size = editor.getContentComponent().getSize();
        int x = pt.x + (size.width - CARD_WIDTH) / 2;
        int y = pt.y + Math.max(0, size.height / 2 - CARD_HEIGHT);
        win.setBounds(x, y, CARD_WIDTH, CARD_HEIGHT);
        win.setAlwaysOnTop(true);
        win.setVisible(true);
        return new EditBridgeOverlay(win, card);
    }

    /** 把进度条推到某个比例（0~1），只在「还在进行」时有意义 */
    public void setProgress(double ratio) {
        SwingUtilities.invokeLater(() -> card.setProgress(ratio));
    }

    /**
     * 收尾：标题换成结果、进度条变蓝满格，1.4 秒后自动关闭。
     * 失败时也走这里，只是文案不同——让用户明确看到「没成」。
     */
    public void finish(String title) {
        SwingUtilities.invokeLater(() -> {
            card.done(title);
            Timer t = new Timer(1400, e -> close());
            t.setRepeats(false);
            t.start();
        });
    }

    /** 立刻收起（比如用户按了 Esc，或者卡片已经过期） */
    public void close() {
        SwingUtilities.invokeLater(() -> {
            window.setVisible(false);
            window.dispose();
        });
    }

    /** 毛玻璃卡片本体：圆角、半透明底、一行标题 + 一行副标题 + 一条进度 */
    private static final class GlassCard extends JComponent {
        private final String title;
        private String detail;
        private double progress = 0.15;
        private boolean done;
        private Color tint = RUNNING;

        GlassCard(String title, String detail) {
            this.title = title;
            this.detail = detail;
            setOpaque(false);
        }

        void setProgress(double ratio) {
            this.progress = Math.max(0, Math.min(1, ratio));
            repaint();
        }

        void done(String newTitle) {
            this.detail = newTitle;
            this.done = true;
            this.progress = 1.0;
            this.tint = DONE;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            // 底：半透明圆角矩形，模拟毛玻璃
            g.setColor(new Color(28, 28, 30, 236));
            g.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 14, 14));
            g.setColor(new Color(255, 255, 255, 26));
            g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, 14, 14));

            g.setColor(new Color(232, 232, 236));
            g.setFont(getFont().deriveFont(Font.BOLD, 13f));
            g.drawString(title, 14, 24);

            if (detail != null && !detail.isEmpty()) {
                g.setColor(done ? new Color(147, 197, 253) : new Color(150, 150, 156));
                g.setFont(getFont().deriveFont(11f));
                g.drawString(detail, 14, 40);
            }

            // 进度条：底槽 + 已走部分
            int barY = getHeight() - 18;
            int barW = getWidth() - 28;
            g.setColor(new Color(255, 255, 255, 30));
            g.fillRoundRect(14, barY, barW, 4, 2, 2);
            g.setColor(tint);
            g.fillRoundRect(14, barY, (int) (barW * progress), 4, 2, 2);

            g.dispose();
        }
    }

    /** 给需要「等卡片出来再转发」的调用方用：卡片有显隐动画之外的开销，留一点余量 */
    public static void settle() {
        try {
            Thread.sleep(250);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** 便利方法：拿当前项目的选中编辑器（没有就返回 null，调用方自己兜） */
    public static Editor currentEditor(Project project) {
        return FileEditorManager.getInstance(project).getSelectedTextEditor();
    }

    /** 让工具窗口获得焦点后不要抢走编辑器的焦点 */
    public static void focusLater(Component c) {
        ApplicationManager.getApplication().invokeLater(c::requestFocusInWindow);
    }
}
