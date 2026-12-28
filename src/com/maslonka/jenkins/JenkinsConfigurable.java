package com.maslonka.jenkins;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JComponent;
import java.awt.event.ActionListener;

/** The page Settings | Tools | Pipeline Desk for Jenkins. */
public final class JenkinsConfigurable implements SearchableConfigurable {
    private record Entered(String url, String user, String token) {}

    private final JenkinsSettings settings = JenkinsSettings.get();
    private final JBTextField address = new JBTextField();
    private final JBTextField user = new JBTextField();
    private final JBPasswordField token = new JBPasswordField();
    private final JBLabel result = new JBLabel();

    @Override
    public @NotNull String getId() {
        return "com.maslonka.jenkins-ci";
    }

    @Override
    public String getDisplayName() {
        return Ui.ID;
    }

    @Override
    public JComponent createComponent() {
        JButton test = new JButton("Test Connection");
        test.addActionListener(e -> test());
        ActionLink create = new ActionLink("Create a Token in Jenkins", (ActionListener) e -> {
            String url = Urls.server(address.getText());
            if (url != null) BrowserUtil.browse(url + "/user/" + Urls.encode(user.getText().trim()) + "/security/");
        });
        JComponent form = FormBuilder.createFormBuilder()
            .addLabeledComponent("Server address:", address)
            .addTooltip("For example https://jenkins.example.com")
            .addLabeledComponent("User name:", user)
            .addLabeledComponent("API token:", token)
            .addTooltip("Kept in the password store of the IDE. Leave it empty to keep the stored one.")
            .addComponentToRightColumn(new BorderLayoutPanel(JBUI.scale(12), 0).addToLeft(test).addToCenter(create))
            .addComponentToRightColumn(result)
            .getPanel();
        return new BorderLayoutPanel().addToTop(form);
    }

    @Override
    public boolean isModified() {
        JenkinsSettings.Saved saved = settings.getState();
        return !address.getText().equals(saved.url) || !user.getText().equals(saved.user) || token.getPassword().length > 0;
    }

    @Override
    public void reset() {
        address.setText(settings.getState().url);
        user.setText(settings.getState().user);
        token.setText("");
        result.setText("");
    }

    @Override
    public void apply() throws ConfigurationException {
        Entered entered = entered();
        ProgressManager.getInstance().runProcessWithProgressSynchronously(
            () -> settings.save(entered.url(), entered.user(), entered.token()), "Saving the Token", false, null, address);
        reset();
        ApplicationManager.getApplication().getMessageBus().syncPublisher(JenkinsSettings.Listener.TOPIC).changed();
    }

    private void test() {
        try {
            Entered entered = entered();
            result.setText(ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
                String used = entered.token().isEmpty() ? settings.token(entered.url(), entered.user()) : entered.token();
                if (used == null || used.isEmpty()) return "Enter the API token.";
                return "Connected as " + new JenkinsClient(entered.url(), entered.user(), used).user() + ".";
            }, "Connecting to Jenkins", true, null));
        } catch (ConfigurationException | JenkinsException e) {
            result.setText(Ui.html(e.getMessage()));
        } catch (Exception e) {
            // Only declared because the call above can throw two different ones.
            throw new IllegalStateException(e);
        }
    }

    private Entered entered() throws ConfigurationException {
        String url = Urls.server(address.getText());
        if (url == null) throw new ConfigurationException("Enter the address of the server, starting with https://");
        if (user.getText().isBlank()) throw new ConfigurationException("Enter your Jenkins user name");
        return new Entered(url, user.getText().trim(), new String(token.getPassword()).trim());
    }
}
