package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import org.jetbrains.annotations.NotNull;

public final class JenkinsToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        JenkinsPanel panel = new JenkinsPanel(project);
        toolWindow.setAdditionalGearActions(new DefaultActionGroup(
            Ui.action("Jenkins Server…", AllIcons.General.Settings, () -> true, () -> Ui.configure(project))));
        Content content = toolWindow.getContentManager().getFactory().createContent(panel, "Jobs", false);
        content.setDisposer(panel);
        content.setPreferredFocusableComponent(panel.jobs);
        content.setCloseable(false);
        toolWindow.getContentManager().addContent(content);
    }
}
