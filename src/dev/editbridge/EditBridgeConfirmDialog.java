package dev.editbridge;

import com.intellij.openapi.project.Project;
import com.intellij.ui.ColorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * 新建文件确认框（苹果风 · 毛玻璃卡片）。
 *
 * 性能上的三个坑，都是实测踩出来的，改之前先看这里：
 * 1) 不要用「整屏窗口 + 自己画毛玻璃底」：IDE 里第一次 show 一个 1920×1080 的窗口
 *    会一次性卡住 EDT 约 900ms，动效直接变跳帧。
 * 2) 不要用 AlphaComposite 淡入整屏图片：软件渲染下一次要 ~1000ms。
 * 3) 真正顺滑的做法：窗口只比卡片大一圈（内容完全静态），靠 setLocation 让系统
 *    搬窗口 —— 画面内容是静止的，位移由窗口服务器合成，实测稳定 18ms/帧。
 *
 * 安全优先：右侧蓝色主按钮是「不要创建」，左侧灰按钮才是「允许创建」，
 * Esc / Enter 一律按不要创建处理。
 */
public final class EditBridgeConfirmDialog extends JDialog {

    /**
     * 卡片外面留的一圈。
     * 注意：这里是 0 —— 试过 18/34，只要窗口不透明，外圈就一定会露出一块
     * 跟真实背景对不上的方板，怎么调色都有接缝。所以窗口直接裁成卡片圆角。
     */
    private static final int MARGIN = 0;
    /** 卡片上升时长 */
    private static final int RISE_MS = 820;
    /** 落位后雾气散开时长 */
    private static final int SETTLE_MS = 320;
    /** 内容区宽度 */
    private static final int CONTENT_W = 462;

    /** 结果码：拒绝 / 允许一次 / 允许并信任 10 分钟 */
    public static final int DENY = 0;
    public static final int ALLOW = 1;
    public static final int ALLOW_AND_TRUST = 2;

    private final List<String> files;
    private final RootPanel root;
    private final CardPanel card;
    private int result = DENY;

    /**
     * 上一次询问是否由用户亲手点了按钮。
     * 自绘卡片默认值是 DENY，如果窗口被外部关掉（失焦、系统抢占、截图工具抢焦点），
     * result 会静静地留在 DENY，看上去和"用户点了 Don't create"一模一样。
     * 有了这个标记，Guard 就能把两种情况分开记日志，排查时不用猜。
     */
    static volatile boolean lastDecided = true;

    private final int finalX;
    private final int startY;
    private final int endY;

    private EditBridgeConfirmDialog(List<String> files) {
        // 不挂 IDE 主窗口当 owner：带 owner 的模态窗口在 macOS 上会被当成 sheet，各种毛病
        super((Frame) null, ModalityType.APPLICATION_MODAL);
        this.files = files;

        setUndecorated(true);
        setAlwaysOnTop(true);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        Rectangle screen = screenBounds();
        card = new CardPanel();
        card.setVeil(0.45);

        Dimension pref = card.getPreferredSize();
        int cardW = pref.width;
        int cardH = pref.height;
        int winW = cardW + MARGIN * 2;
        int winH = cardH + MARGIN * 2;

        finalX = screen.x + (screen.width - winW) / 2;
        endY = screen.y + (screen.height - winH) / 2 - JBUI.scale(8);
        startY = screen.y + screen.height + JBUI.scale(4);

        // 只截窗口那一小块做毛玻璃，尺寸小、开销小
        root = new RootPanel(MARGIN > 0 ? capture(new Rectangle(finalX, endY, winW, winH), winW, winH) : null,
                cardW, cardH);
        root.setLayout(null);
        setContentPane(root);

        card.setBounds(MARGIN, MARGIN, cardW, cardH);
        root.add(card);

        setSize(winW, winH);
        setLocation(finalX, startY);

        // 把窗口本身裁成圆角：不这么做的话，不透明窗口会在卡片外留一个方框
        try {
            float r = JBUI.scale(20f);
            setShape(new RoundRectangle2D.Float(0, 0, winW, winH, r * 2, r * 2));
        } catch (Throwable ignored) {
            // 不支持就退回矩形
        }

        try {
            setOpacity(0f);
        } catch (Throwable ignored) {
            // 不支持就退化：只做位移
        }

        bindKeys();

        // 等窗口真正上屏再开始，别把首帧开销算进动画时间里
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                SwingUtilities.invokeLater(EditBridgeConfirmDialog.this::rise);
            }
        });
    }

    /** 阻塞式询问；返回 true 表示允许创建 */
    public static boolean ask(Project project, List<String> files) {
        return askDetailed(project, files) != DENY;
    }

    /** 阻塞式询问；返回 DENY / ALLOW / ALLOW_AND_TRUST */
    public static int askDetailed(Project project, List<String> files) {
        EditBridgeConfirmDialog dialog = new EditBridgeConfirmDialog(files);
        dialog.setVisible(true);   // 模态，关闭后才返回
        return dialog.result;
    }

    private void bindKeys() {
        lastDecided = false;
        JRootPane r = getRootPane();
        InputMap im = r.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = r.getActionMap();

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "editbridge.deny");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "editbridge.deny");
        am.put("editbridge.deny", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                lastDecided = true;
                result = DENY;
                dispose();
            }
        });
    }

    /** 卡片从屏幕底部升到正中；窗口内容静止，只有位置在变，所以很省 */
    private void rise() {
        final long startAt = System.currentTimeMillis();

        Timer timer = new Timer(16, null);
        timer.addActionListener(e -> {
            double p = Math.min(1.0, (System.currentTimeMillis() - startAt) / (double) RISE_MS);
            double eased = 1 - Math.pow(1 - p, 3);      // easeOutCubic

            setLocation(finalX, (int) Math.round(startY + (endY - startY) * eased));
            try {
                // 透明度在前 40% 行程走完，避免后半段还在飘
                setOpacity((float) Math.min(1.0, eased / 0.4));
            } catch (Throwable ignored) {
            }

            if (p >= 1.0) {
                ((Timer) e.getSource()).stop();
                settle();
            }
        });
        timer.start();
    }

    /** 落位后把雾散掉，做出对焦感 */
    private void settle() {
        final long startAt = System.currentTimeMillis();
        Timer timer = new Timer(16, null);
        timer.addActionListener(e -> {
            double p = Math.min(1.0, (System.currentTimeMillis() - startAt) / (double) SETTLE_MS);
            double eased = p * p * (3 - 2 * p);
            card.setVeil(0.45 * (1 - eased));
            card.repaint();
            if (p >= 1.0) {
                ((Timer) e.getSource()).stop();
            }
        });
        timer.start();
    }

    // ---------------- 底面：毛玻璃 + 投影（全部预渲染，动画期间不重画） ----------------

    private class RootPanel extends JPanel {

        private final BufferedImage frosted;
        private final BufferedImage shadowImage;

        RootPanel(BufferedImage frosted, int cardW, int cardH) {
            this.frosted = frosted;
            this.shadowImage = renderShadow(cardW, cardH);
            setOpaque(true);
            setBackground(new Color(22, 23, 26));
            setDoubleBuffered(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setColor(new Color(22, 23, 26));
                g2.fillRect(0, 0, getWidth(), getHeight());

                // 边缘用实拍背景，中心用卡片盖住；窗口已被裁成圆角，不会露方框
                if (frosted != null) {
                    g2.drawImage(frosted, 0, 0, null);
                }

                // 投影整张贴上去
                if (shadowImage != null) {
                    g2.drawImage(shadowImage, 0, 0, null);
                }
            } finally {
                g2.dispose();
            }
        }

        /** 预渲染一次投影，动画期间零成本 */
        private BufferedImage renderShadow(int cardW, int cardH) {
            if (MARGIN <= 0) {
                return null;
            }
            BufferedImage img = new BufferedImage(cardW + MARGIN * 2, cardH + MARGIN * 2,
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = img.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                float radius = JBUI.scale(20f);
                int layers = 12;
                for (int i = layers; i >= 1; i--) {
                    int spread = JBUI.scale(1 + i * 2);
                    int alpha = (int) Math.round(Math.max(0, 5.4 - i * 0.36));
                    if (alpha <= 0) {
                        continue;
                    }
                    g2.setColor(new Color(0, 0, 0, alpha));
                    g2.fill(new RoundRectangle2D.Float(
                            MARGIN - spread, MARGIN - spread + JBUI.scale(6),
                            cardW + spread * 2f, cardH + spread * 2f,
                            radius + spread, radius + spread));
                }
            } finally {
                g2.dispose();
            }
            return img;
        }
    }

    // ---------------- 卡片本体 ----------------

    private class CardPanel extends JPanel {

        private double veil = 0.0;

        CardPanel() {
            setOpaque(false);
            setLayout(new BorderLayout());
            setBorder(JBUI.Borders.empty(26, 28, 24, 28));
            add(buildContent(), BorderLayout.CENTER);
        }

        void setVeil(double v) {
            veil = v;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());
                float radius = JBUI.scale(20f);
                int w = getWidth();
                int h = getHeight();

                if (dark) {
                    g2.setColor(new Color(38, 40, 45, 244));
                    g2.fill(new RoundRectangle2D.Float(0, 0, w, h, radius, radius));
                    g2.setColor(new Color(255, 255, 255, 14));
                    g2.fill(new RoundRectangle2D.Float(0, 0, w, h * 0.45f, radius, radius));
                } else {
                    g2.setColor(new Color(252, 252, 253, 248));
                    g2.fill(new RoundRectangle2D.Float(0, 0, w, h, radius, radius));
                    g2.setColor(new Color(255, 255, 255, 130));
                    g2.fill(new RoundRectangle2D.Float(0, 0, w, h * 0.45f, radius, radius));
                }

                g2.setStroke(new BasicStroke(JBUI.scale(1f)));
                g2.setColor(dark ? new Color(255, 255, 255, 34) : new Color(0, 0, 0, 16));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, radius, radius));
            } finally {
                g2.dispose();
            }
        }

        @Override
        public void paint(Graphics g) {
            super.paint(g);
            if (veil > 0.01) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());
                    g2.setColor(dark
                            ? new Color(20, 21, 24, (int) (255 * veil))
                            : new Color(248, 248, 250, (int) (255 * veil)));
                    g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(),
                            JBUI.scale(20f), JBUI.scale(20f)));
                } finally {
                    g2.dispose();
                }
            }
        }
    }

    // ---------------- 屏幕与磨砂底 ----------------

    private static Rectangle screenBounds() {
        try {
            GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
            return gd.getDefaultConfiguration().getBounds();
        } catch (Throwable t) {
            return new Rectangle(0, 0, 1440, 900);
        }
    }

    /**
     * 只截窗口那一小块，原样当背景用。
     * 为什么不模糊：窗口本身不透明，外圈只要和真实背景对得上，边界就完全看不出来；
     * 一模糊反而会露出一个灰方块。卡片自己的玻璃色已经够「磨砂」了。
     */
    private static BufferedImage capture(Rectangle region, int outW, int outH) {
        try {
            BufferedImage shot = new Robot().createScreenCapture(region);
            // 只取四个角（卡片盖不到的地方）的平均色当外圈底色，才和真实背景对得上
            long r = 0;
            long g = 0;
            long b = 0;
            long n = 0;
            int bw = shot.getWidth() / 3;
            int bh = shot.getHeight() / 3;
            int[][] corners = {{0, 0}, {shot.getWidth() - bw, 0},
                    {0, shot.getHeight() - bh}, {shot.getWidth() - bw, shot.getHeight() - bh}};
            for (int[] c : corners) {
                for (int y = c[1]; y < c[1] + bh; y += 3) {
                    for (int x = c[0]; x < c[0] + bw; x += 3) {
                        int rgb = shot.getRGB(x, y);
                        r += (rgb >> 16) & 0xFF;
                        g += (rgb >> 8) & 0xFF;
                        b += rgb & 0xFF;
                        n++;
                    }
                }
            }
            if (n == 0) {
                return null;
            }
            BufferedImage out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = out.createGraphics();
            g2.setColor(new Color((int) (r / n), (int) (g / n), (int) (b / n)));
            g2.fillRect(0, 0, outW, outH);
            g2.dispose();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private JComponent buildContent() {
        final int width = JBUI.scale(CONTENT_W);
        boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

        // ---- 1. 标题区：新建文件图标 + 标题 + 一句话说明 ----
        JPanel header = new JPanel(new BorderLayout(JBUI.scale(14), 0));
        header.setOpaque(false);
        header.add(new NewFileBadge(), BorderLayout.WEST);

        JPanel texts = new JPanel();
        texts.setOpaque(false);
        texts.setLayout(new BoxLayout(texts, BoxLayout.Y_AXIS));

        JLabel title = new JLabel("Allow AI to create new files?");
        title.setFont(title.getFont().deriveFont(Font.BOLD, JBUI.scale(15.5f)));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        texts.add(title);
        texts.add(Box.createVerticalStrut(JBUI.scale(6)));

        JLabel subtitle = new JLabel("They don't exist yet \u2014 created and opened right away.");
        subtitle.setFont(subtitle.getFont().deriveFont(Font.PLAIN, JBUI.scale(12f)));
        subtitle.setForeground(soft(190));
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        texts.add(subtitle);

        header.add(texts, BorderLayout.CENTER);
        header.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.setPreferredSize(new Dimension(width, JBUI.scale(52)));
        header.setMaximumSize(new Dimension(width, JBUI.scale(52)));
        content.add(header);

        content.add(Box.createVerticalStrut(JBUI.scale(18)));

        // ---- 2. 文件清单（重点视觉区）：独立卡片 + 高对比等宽路径 ----
        JPanel rows = new JPanel();
        rows.setOpaque(false);
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        // 上下留白，让清单在卡片里垂直居中，不贴着上沿
        rows.setBorder(JBUI.Borders.empty(10, 12, 10, 12));

        int shown = Math.min(files.size(), 6);
        for (int i = 0; i < shown; i++) {
            rows.add(fileRow(files.get(i), dark));
            if (i < shown - 1) {
                rows.add(Box.createVerticalStrut(JBUI.scale(3)));
            }
        }
        if (files.size() > shown) {
            rows.add(Box.createVerticalStrut(JBUI.scale(4)));
            JLabel more = new JLabel("…and " + (files.size() - shown) + " more");
            more.setFont(more.getFont().deriveFont(Font.PLAIN, JBUI.scale(11f)));
            more.setForeground(soft(150));
            more.setAlignmentX(Component.LEFT_ALIGNMENT);
            rows.add(more);
        }

        JScrollPane scroll = new JScrollPane(rows);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(JBUI.scale(18));

        FileCard fileCard = new FileCard();
        fileCard.setLayout(new BorderLayout());
        fileCard.add(scroll, BorderLayout.CENTER);

        int rowsH = shown * JBUI.scale(24) + Math.max(0, shown - 1) * JBUI.scale(3);
        int listH = Math.min(rowsH + JBUI.scale(22), JBUI.scale(176));
        fileCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        fileCard.setPreferredSize(new Dimension(width, listH));
        fileCard.setMinimumSize(new Dimension(width, listH));
        fileCard.setMaximumSize(new Dimension(width, listH));
        content.add(fileCard);

        content.add(Box.createVerticalStrut(JBUI.scale(16)));

        // ---- 3. 安全提示：对比度提上来，字号别太小 ----
        JLabel hint = new JLabel("<html>\"Don't create\" cancels this batch — nothing is added.</html>");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, JBUI.scale(11.5f)));
        hint.setForeground(soft(190));
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        hint.setPreferredSize(new Dimension(width, JBUI.scale(20)));
        hint.setMaximumSize(new Dimension(width, JBUI.scale(20)));
        content.add(hint);

        content.add(Box.createVerticalStrut(JBUI.scale(20)));

        // ---- 4. 按钮行：左「允许创建」次要，右「不要创建」主按钮（安全默认）----
        JPanel row = new JPanel(new FlowLayout(FlowLayout.RIGHT, JBUI.scale(10), 0));
        row.setOpaque(false);

        PillButton allow = new PillButton("Allow", Style.SECONDARY);
        allow.addActionListener(e -> {
            lastDecided = true;
            result = ALLOW;
            dispose();
        });
        PillButton deny = new PillButton("Don't create", Style.PRIMARY);
        deny.addActionListener(e -> {
            lastDecided = true;
            result = DENY;
            dispose();
        });

        // 高频场景的减压阀：很轻的纯文字，不抢注意力，也不预选
        JLabel trust = new JLabel("<html><u>Don't ask again for 10 min</u></html>");
        trust.setFont(trust.getFont().deriveFont(Font.PLAIN, JBUI.scale(11f)));
        trust.setForeground(soft(130));
        trust.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        trust.setToolTipText("New-file requests from this project are allowed without asking for 10 minutes, then asking resumes automatically.");
        trust.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                lastDecided = true;
                result = ALLOW_AND_TRUST;
                dispose();
            }

            @Override
            public void mouseEntered(MouseEvent e) {
                trust.setForeground(soft(200));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                trust.setForeground(soft(130));
            }
        });
        row.add(trust);

        row.add(allow);
        row.add(deny);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setPreferredSize(new Dimension(width, JBUI.scale(34)));
        row.setMaximumSize(new Dimension(width, JBUI.scale(34)));
        content.add(row);

        return content;
    }

    /** 一行文件：类型小图标 + 等宽路径，悬停可看完整路径 */
    private JComponent fileRow(String path, boolean dark) {
        JPanel line = new JPanel(new BorderLayout(JBUI.scale(9), 0));
        line.setOpaque(false);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        line.setMaximumSize(new Dimension(JBUI.scale(CONTENT_W), JBUI.scale(24)));
        line.setPreferredSize(new Dimension(JBUI.scale(CONTENT_W), JBUI.scale(24)));
        line.setToolTipText(path);

        FileGlyph glyph = new FileGlyph(path);
        JPanel glyphBox = new JPanel(new BorderLayout());
        glyphBox.setOpaque(false);
        glyphBox.setPreferredSize(new Dimension(JBUI.scale(16), JBUI.scale(24)));
        glyphBox.add(glyph, BorderLayout.CENTER);
        line.add(glyphBox, BorderLayout.WEST);

        JLabel label = new JLabel(path);
        label.setFont(new Font(Font.MONOSPACED, Font.PLAIN, (int) JBUI.scale(12f)));
        label.setForeground(UIUtil.getLabelForeground());
        label.setToolTipText(path);
        line.add(label, BorderLayout.CENTER);

        return line;
    }

    private static Color soft(int alpha) {
        Color fg = UIUtil.getLabelForeground();
        return new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), alpha);
    }

    // ---------------- 小组件 ----------------

    /** 文件清单的底板：圆角 + 细边框 + 比卡片略深的底 */
    private static class FileCard extends JPanel {
        FileCard() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());
                float radius = JBUI.scale(10f);
                int w = getWidth();
                int h = getHeight();

                g2.setColor(dark ? new Color(255, 255, 255, 12) : new Color(0, 0, 0, 10));
                g2.fill(new RoundRectangle2D.Float(0, 0, w, h, radius, radius));

                g2.setStroke(new BasicStroke(JBUI.scale(1f)));
                g2.setColor(dark ? new Color(255, 255, 255, 36) : new Color(0, 0, 0, 22));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, radius, radius));
            } finally {
                g2.dispose();
            }
        }
    }

    /** 小文件图标：按扩展名上色，认不出来的走灰色 */
    private static class FileGlyph extends JComponent {
        private final Color tint;

        FileGlyph(String path) {
            String lower = path == null ? "" : path.toLowerCase();
            if (lower.endsWith(".cpp") || lower.endsWith(".cc") || lower.endsWith(".cxx")) {
                tint = new Color(88, 166, 255);
            } else if (lower.endsWith(".h") || lower.endsWith(".hpp")) {
                tint = new Color(126, 200, 227);
            } else if (lower.endsWith(".md") || lower.endsWith(".txt")) {
                tint = new Color(160, 165, 175);
            } else if (lower.endsWith(".json") || lower.endsWith(".xml")) {
                tint = new Color(240, 190, 100);
            } else {
                tint = new Color(150, 155, 165);
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = Math.min(getWidth(), JBUI.scale(12));
                int h = Math.min(getHeight(), JBUI.scale(14));
                int x = (getWidth() - w) / 2;
                int y = (getHeight() - h) / 2;

                g2.setColor(tint);
                g2.setStroke(new BasicStroke(JBUI.scale(1.3f)));
                g2.draw(new RoundRectangle2D.Float(x + 0.5f, y + 0.5f, w - 1, h - 1,
                        JBUI.scale(2.5f), JBUI.scale(2.5f)));

                // 右上角折角
                int fold = JBUI.scale(4);
                g2.drawLine(x + w - fold, y + 1, x + w - fold, y + fold);
                g2.drawLine(x + w - fold, y + fold, x + w - 1, y + fold);
            } finally {
                g2.dispose();
            }
        }
    }

    /** 头部徽标：一张纸 + 右下角加号，贴合「新建文件」 */
    private static class NewFileBadge extends JComponent {
        NewFileBadge() {
            setPreferredSize(new Dimension(JBUI.scale(48), JBUI.scale(48)));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                int w = getWidth();
                int h = getHeight();

                // 渐变底
                g2.setPaint(new GradientPaint(0, 0, new Color(10, 132, 255), 0, h, new Color(56, 217, 169)));
                g2.fill(new RoundRectangle2D.Float(1, 1, w - 2, h - 2, JBUI.scale(12f), JBUI.scale(12f)));

                // 纸张（白描边）
                float pw = w * 0.40f;
                float ph = h * 0.48f;
                float px = (w - pw) / 2f - JBUI.scale(2.5f);
                float py = (h - ph) / 2f - JBUI.scale(1.5f);
                g2.setColor(new Color(255, 255, 255, 238));
                g2.setStroke(new BasicStroke(JBUI.scale(1.6f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new RoundRectangle2D.Float(px, py, pw, ph, JBUI.scale(2.5f), JBUI.scale(2.5f)));
                // 折角
                float fold = pw * 0.34f;
                g2.drawLine((int) (px + pw - fold), (int) py, (int) (px + pw - fold), (int) (py + fold));
                g2.drawLine((int) (px + pw - fold), (int) (py + fold), (int) (px + pw), (int) (py + fold));

                // 右下角加号
                float cx = w * 0.70f;
                float cy = h * 0.72f;
                float r = JBUI.scale(8.5f);
                g2.setColor(new Color(10, 132, 255));
                g2.fill(new RoundRectangle2D.Float(cx - r, cy - r, r * 2, r * 2, r, r));
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(JBUI.scale(1.7f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                float arm = r * 0.52f;
                g2.draw(new java.awt.geom.Line2D.Float(cx - arm, cy, cx + arm, cy));
                g2.draw(new java.awt.geom.Line2D.Float(cx, cy - arm, cx, cy + arm));
            } finally {
                g2.dispose();
            }
        }
    }

    private enum Style { PRIMARY, SECONDARY }

    /** 胶囊按钮：高度统一，宽度自适应文案 */
    private static class PillButton extends JButton {
        private final String labelText;
        private final Style style;

        PillButton(String labelText, Style style) {
            super(labelText);
            this.labelText = labelText;
            this.style = style;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(getFont().deriveFont(style == Style.PRIMARY ? Font.BOLD : Font.PLAIN,
                    JBUI.scale(12.5f)));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setBorder(JBUI.Borders.empty());
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int w = fm.stringWidth(labelText) + JBUI.scale(40);
            return new Dimension(w, JBUI.scale(32));
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                float radius = JBUI.scale(8f);
                boolean dark = ColorUtil.isDark(UIUtil.getPanelBackground());
                boolean hover = getModel().isRollover();
                boolean pressed = getModel().isPressed();

                Color base;
                Color textColor;
                if (style == Style.PRIMARY) {
                    base = new Color(10, 132, 255);
                    if (hover) {
                        base = new Color(38, 150, 255);
                    }
                    if (pressed) {
                        base = new Color(0, 112, 232);
                    }
                    textColor = Color.WHITE;
                } else {
                    base = dark ? new Color(255, 255, 255, 26) : new Color(0, 0, 0, 14);
                    if (hover) {
                        base = dark ? new Color(255, 255, 255, 44) : new Color(0, 0, 0, 24);
                    }
                    if (pressed) {
                        base = dark ? new Color(255, 255, 255, 58) : new Color(0, 0, 0, 34);
                    }
                    textColor = soft(228);
                }

                g2.setColor(base);
                g2.fill(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, radius, radius));
                if (style == Style.SECONDARY) {
                    g2.setColor(dark ? new Color(255, 255, 255, 30) : new Color(0, 0, 0, 22));
                    g2.setStroke(new BasicStroke(JBUI.scale(1f)));
                    g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, radius, radius));
                }

                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                g2.setColor(textColor);
                g2.drawString(labelText, (w - fm.stringWidth(labelText)) / 2,
                        (h - fm.getHeight()) / 2 + fm.getAscent());
            } finally {
                g2.dispose();
            }
        }
    }
}
