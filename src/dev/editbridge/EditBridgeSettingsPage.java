package dev.editbridge;

import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;

/**
 * 设置页：Settings → Tools → EditBridge
 */
public class EditBridgeSettingsPage implements Configurable {

    private JPanel root;
    private JSpinner portSpinner;
    private JBCheckBox autoOpenBox;
    private JBCheckBox typewriterBox;
    private JBCheckBox confirmNewBox;
    private JBCheckBox allowOverwriteBox;
    private JBCheckBox requireTokenBox;
    private JBCheckBox allowOutsideBox;
    private JBCheckBox nativeDialogBox;
    private JBCheckBox clipboardWatchBox;
    private JBCheckBox promptMissingPathBox;
    private JBTextField tokenField;

    @Override
    public String getDisplayName() {
        return "EditBridge";
    }

    @Nullable
    @Override
    public JComponent createComponent() {
        root = new JPanel(new GridBagLayout());
        root.setBorder(JBUI.Borders.empty(10));
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = JBUI.insets(4, 0);
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0;
        gc.gridy = 0;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;

        portSpinner = new JSpinner(new SpinnerNumberModel(7788, 1024, 65535, 1));
        root.add(row("监听端口", portSpinner), gc);

        gc.gridy++;
        autoOpenBox = new JBCheckBox("写入后自动在编辑器打开文件");
        root.add(autoOpenBox, gc);

        gc.gridy++;
        confirmNewBox = new JBCheckBox("新建文件前必须问我（关掉后 AI 可自行创建，不建议）");
        root.add(confirmNewBox, gc);

        gc.gridy++;
        allowOverwriteBox = new JBCheckBox("允许在面板里整文件覆盖已有文件（接口永远禁止，建议关闭）");
        root.add(allowOverwriteBox, gc);

        gc.gridy++;
        typewriterBox = new JBCheckBox("写文件时逐字展开（字幕式动画）");
        root.add(typewriterBox, gc);

        gc.gridy++;
        allowOutsideBox = new JBCheckBox("允许写入项目目录以外的绝对路径（有风险，建议关闭）");
        root.add(allowOutsideBox, gc);

        gc.gridy++;
        nativeDialogBox = new JBCheckBox("用系统原生确认框（Windows / Linux 上默认开启，macOS 上默认关闭）");
        root.add(nativeDialogBox, gc);

        gc.gridy++;
        clipboardWatchBox = new JBCheckBox("监听剪贴板：网页版 AI 复制出来的代码块自动写入项目（默认关闭）");
        root.add(clipboardWatchBox, gc);

        gc.gridy++;
        promptMissingPathBox = new JBCheckBox("剪贴板代码块没写文件名时，弹框让我手填路径（关掉则直接跳过）");
        root.add(promptMissingPathBox, gc);

        gc.gridy++;
        requireTokenBox = new JBCheckBox("要求请求携带访问令牌");
        root.add(requireTokenBox, gc);

        gc.gridy++;
        tokenField = new JBTextField();
        tokenField.setColumns(24);
        JButton regen = new JButton("重新生成");
        regen.addActionListener(e -> {
            tokenField.setText(EditBridgeServer.randomToken());
            Messages.showInfoMessage("新令牌：" + tokenField.getText(), "EditBridge");
        });
        JPanel tokenRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        tokenRow.add(tokenField);
        tokenRow.add(regen);
        root.add(row("访问令牌", tokenRow), gc);

        gc.gridy++;
        JBLabel hint = new JBLabel("<html><span style='color:" + UIUtil.getInactiveTextColor().getRGB()
                + "'>服务只监听 127.0.0.1，局域网内其它设备访问不到。改端口后会自动重启服务。</span></html>");
        root.add(hint, gc);

        reset();
        return root;
    }

    private JComponent row(String label, JComponent field) {
        JPanel panel = new JPanel(new BorderLayout(10, 0));
        JBLabel l = new JBLabel(label);
        l.setPreferredSize(new Dimension(110, l.getPreferredSize().height));
        panel.add(l, BorderLayout.WEST);
        panel.add(field, BorderLayout.CENTER);
        return panel;
    }

    @Override
    public boolean isModified() {
        EditBridgeSettings.Data d = EditBridgeSettings.getInstance().d();
        return ((Integer) portSpinner.getValue()) != d.port
                || autoOpenBox.isSelected() != d.autoOpen
                || typewriterBox.isSelected() != d.typewriter
                || confirmNewBox.isSelected() != d.confirmNewFiles
                || allowOverwriteBox.isSelected() != d.allowOverwrite
                || allowOutsideBox.isSelected() != d.allowOutsideProject
                || nativeDialogBox.isSelected() != d.nativeDialog
                || clipboardWatchBox.isSelected() != d.clipboardWatch
                || promptMissingPathBox.isSelected() != d.promptMissingPath
                || requireTokenBox.isSelected() != d.requireToken
                || !tokenField.getText().trim().equals(d.token);
    }

    @Override
    public void apply() {
        EditBridgeSettings.Data d = EditBridgeSettings.getInstance().d();
        int oldPort = d.port;
        d.port = (Integer) portSpinner.getValue();
        d.autoOpen = autoOpenBox.isSelected();
        d.typewriter = typewriterBox.isSelected();
        d.confirmNewFiles = confirmNewBox.isSelected();
        d.allowOverwrite = allowOverwriteBox.isSelected();
        d.allowOutsideProject = allowOutsideBox.isSelected();
        d.nativeDialog = nativeDialogBox.isSelected();
        d.clipboardWatch = clipboardWatchBox.isSelected();
        d.promptMissingPath = promptMissingPathBox.isSelected();
        d.requireToken = requireTokenBox.isSelected();
        d.token = tokenField.getText().trim();
        if (EditBridgeServer.isRunning() && oldPort != d.port) {
            EditBridgeServer.restart();
        }
    }

    @Override
    public void reset() {
        EditBridgeSettings.Data d = EditBridgeSettings.getInstance().d();
        if (portSpinner != null) {
            portSpinner.setValue(d.port);
            autoOpenBox.setSelected(d.autoOpen);
            typewriterBox.setSelected(d.typewriter);
            confirmNewBox.setSelected(d.confirmNewFiles);
            allowOutsideBox.setSelected(d.allowOutsideProject);
            allowOverwriteBox.setSelected(d.allowOverwrite);
            nativeDialogBox.setSelected(d.nativeDialog);
            clipboardWatchBox.setSelected(d.clipboardWatch);
            promptMissingPathBox.setSelected(d.promptMissingPath);
            requireTokenBox.setSelected(d.requireToken);
            tokenField.setText(d.token);
        }
    }
}
