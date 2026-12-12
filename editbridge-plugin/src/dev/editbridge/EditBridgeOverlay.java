package dev.editbridge;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.ui.ColorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/**
 * 写入时浮在编辑器上的一小块"毛玻璃"卡片。
 * 半透明、圆角、细边，底下代码能透出来；带一条进度线。
 * 任何一步失败都静默降级，不影响写文件本身。
 *
 * 现在也用来说 Blender 的进度：标题可以换，完成后变蓝再自己收起来。
 */
public final class EditBridgeOverlay {

    private final JBPopup popup;
    private final GlassCard card;

    private EditBridgeOverlay(JBPopup popup, GlassCard card) {
        this.popup = popup;
        this.card = card;
    }

    /** 写入文件时用：标题固定，副标题是文件名。 */
    public static EditBridgeOverlay show(Editor editor, String fileName) {
        return show(editor, "正在展开代码", fileName);
    }

    /** 自定义标题和副标题；失败返回 null。 */
    public static EditBridgeOverlay show(Editor editor, String title, String detail) {
        try {
            if (editor == null || editor.isDisposed()) {
                return null;
            }
            GlassCard card = new GlassCard(title, detail);
            JBPopup popup = JBPopupFactory.getInstance()
                    .createComponentPopupBuilder(card, null)
                    .setRequestFocus(false)
                    .setFocusable(false)
                    .setResizable(false)
                    .setMovable(false)
                    .setCancelOnClickOutside(false)
                    .setCancelKeyEnabled(false)
                    .setShowShadow(false)
                    .createPopup();
            popup.showInCenterOf(editor.getContentComponent());
            EditBridgeServer.log("毛玻璃浮层已显示：" + title);
            return new EditBridgeOverlay(popup, card);
        } catch (Throwable t) {
            EditBridgeServer.log("浮层创建失败：" + t);
            return null;
        }
    }

    /** 0~1 的进度 */
    public void setProgress(double progress) {
        try {
            card.setProgress(progress);
        } catch (Throwable ignored) {
        }
    }

    /** 切到"完成"：进度条满、变蓝、换标题，1.4 秒后自动收起来。 */
    public void finish(String title) {
        try {
            card.setDone(title);
            Timer t = new Timer(1400, e -> close());
            t.setRepeats(false);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    public void close() {
        try {
            popup.cancel();
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 毛玻璃卡片本体 ----------------

    private static class GlassCard extends JComponent {

        private String title;
        private final String detail;
        private double progress = 0;
        private boolean done = false;

        GlassCard(String title, String detail) {
            this.title = title;
            this.detail = detail;
            setOpaque(false);
            setPreferredSize(new Dimension(JBUI.scale(300), JBUI.scale(78)));
        }

        void setProgress(double p) {
            this.progress = Math.max(0, Math.min(1, p));
            repaint();
        }

        void setDone(String newTitle) {
            this.title = newTitle;
            this.done = true;
            this.progress = 1.0;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                int w = getWidth();
                int h = getHeight();
                float radius = JBUI.scale(16f);
                boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());

                // 1) 毛玻璃底：几层极淡的白/黑叠起来，模拟"磨砂透光"
                RoundRectangle2D body = new RoundRectangle2D.Float(1, 1, w - 2, h - 2, radius, radius);
                if (dark) {
                    g2.setColor(new Color(255, 255, 255, 22));
                    g2.fill(body);
                    g2.setColor(new Color(255, 255, 255, 12));
                    g2.fill(new RoundRectangle2D.Float(1, 1, w - 2, (h - 2) * 0.55f, radius, radius));
                } else {
                    g2.setColor(new Color(255, 255, 255, 190));
                    g2.fill(body);
                    g2.setColor(new Color(255, 255, 255, 120));
                    g2.fill(new RoundRectangle2D.Float(1, 1, w - 2, (h - 2) * 0.55f, radius, radius));
                }

                // 2) 细边，让边缘有一点玻璃的"厚度感"
                g2.setStroke(new BasicStroke(JBUI.scale(1f)));
                g2.setColor(dark ? new Color(255, 255, 255, 34) : new Color(0, 0, 0, 20));
                g2.draw(body);

                // 3) 文字
                Color fg = UIUtil.getLabelForeground();
                int left = JBUI.scale(18);
                int top = JBUI.scale(20);

                g2.setFont(getFont().deriveFont(Font.BOLD, JBUI.scale(12.5f)));
                g2.setColor(done
                        ? new Color(59, 130, 246, 240)
                        : new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 235));
                g2.drawString(title, left, top);

                g2.setFont(getFont().deriveFont(Font.PLAIN, JBUI.scale(11f)));
                g2.setColor(new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 150));
                String shown = detail == null ? "" : detail;
                if (shown.length() > 34) {
                    shown = "…" + shown.substring(shown.length() - 33);
                }
                g2.drawString(shown, left, top + JBUI.scale(18));

                // 4) 进度线：完成时整条变蓝
                int barY = h - JBUI.scale(16);
                int barX = left;
                int barW = w - left * 2;
                int barH = JBUI.scale(3);
                g2.setColor(dark ? new Color(255, 255, 255, 30) : new Color(0, 0, 0, 24));
                g2.fill(new RoundRectangle2D.Float(barX, barY, barW, barH, barH, barH));

                int filled = done ? barW : (int) (barW * progress);
                if (filled > 0) {
                    g2.setColor(done
                            ? new Color(59, 130, 246, 220)
                            : new Color(56, 217, 169, 210));
                    g2.fill(new RoundRectangle2D.Float(barX, barY, Math.max(filled, barH), barH, barH, barH));
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
