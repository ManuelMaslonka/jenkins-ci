package com.maslonka.jenkins;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.util.ui.StatusText;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.event.MouseEvent;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** What the panels share. */
final class Ui {
    /** Of the tool window and of the notifications. */
    static final String ID = "Pipeline Desk for Jenkins";

    private static final Key<String> TAB = Key.create("JenkinsCi.tab");

    private Ui() {}

    static AnAction action(String text, Icon icon, BooleanSupplier enabled, Runnable perform) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(enabled.getAsBoolean());
            }

            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                perform.run();
            }
        };
    }

    /** A vertical toolbar for the left side of {@code target}. */
    static JComponent toolbar(JComponent target, DefaultActionGroup actions) {
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar(ID, actions, false);
        toolbar.setTargetComponent(target);
        return toolbar.getComponent();
    }

    static void onDoubleClick(JComponent component, Runnable perform) {
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(@NotNull MouseEvent event) {
                perform.run();
                return true;
            }
        }.installOn(component);
    }

    /** Opens a closable tab of the tool window, or the one that already shows {@code key}. */
    static <T extends JComponent & Disposable> void openTab(Project project, String key, String title, Supplier<T> create) {
        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ID);
        if (toolWindow == null) return;
        ContentManager manager = toolWindow.getContentManager();
        Content content = null;
        for (Content open : manager.getContents()) if (key.equals(open.getUserData(TAB))) content = open;
        if (content == null) {
            T panel = create.get();
            content = manager.getFactory().createContent(panel, title, false);
            content.setDisposer(panel);
            content.putUserData(TAB, key);
            manager.addContent(content);
        }
        toolWindow.activate(null);
        manager.setSelectedContent(content, true);
    }

    static void openPage(Project project, JenkinsClient client, String path, String title) {
        String url = client.url + path;
        if (JBCefApp.isSupported()) openTab(project, url, title, () -> new WebPanel(client, url));
        else BrowserUtil.browse(url);
    }

    static void configure(Project project) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, JenkinsConfigurable.class);
    }

    /** {@code 850 ms}, {@code 12 s}, {@code 3 m 38 s}. */
    static String duration(long millis) {
        return millis < 1000 ? Math.max(0, millis) + " ms" : StringUtil.formatDuration(millis / 1000 * 1000);
    }

    /** Shows {@code text} in an empty list. Such a text does not wrap by itself, so a narrow list would cut it off. */
    static StatusText message(StatusText target, String text) {
        String[] lines = text.replaceAll("(.{1,32})(\\s+|$)", "$1\n").split("\n");
        target.setText(lines[0]);
        for (int i = 1; i < lines.length; i++) target.appendLine(lines[i]);
        return target;
    }

    /** Text from the server for a label, which breaks long lines. */
    static String html(String text) {
        String body = StringUtil.escapeXmlEntities(text).replace("\n", "<br>");
        return text.length() > 90 ? "<html><body width='420'>" + body : "<html>" + body;
    }
}
