package com.maslonka.jenkins;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.NotNull;

/** The server is shared by all projects. The token lives in the password store of the IDE, which must not be used on the UI thread. */
@Service(Service.Level.APP)
@State(name = "JenkinsCi", storages = @Storage("jenkins-ci.xml"))
public final class JenkinsSettings implements PersistentStateComponent<JenkinsSettings.Saved> {
    public static final class Saved {
        public String url = "";
        public String user = "";
        public String view = "";
    }

    /** Tells that the server or the login changed. */
    interface Listener {
        @Topic.AppLevel
        Topic<Listener> TOPIC = Topic.create("Jenkins server", Listener.class);

        void changed();
    }

    private Saved saved = new Saved();

    static JenkinsSettings get() {
        return ApplicationManager.getApplication().getService(JenkinsSettings.class);
    }

    @Override
    public @NotNull Saved getState() {
        return saved;
    }

    @Override
    public void loadState(@NotNull Saved state) {
        saved = state;
    }

    String token(String url, String user) {
        return PasswordSafe.getInstance().getPassword(attributes(url, user));
    }

    /** Null until the server and the token are filled in. */
    JenkinsClient client() {
        String url = saved.url;
        String user = saved.user;
        if (url.isEmpty() || user.isEmpty()) return null;
        String token = token(url, user);
        return token == null || token.isEmpty() ? null : new JenkinsClient(url, user, token);
    }

    /** An empty {@code token} keeps the stored one. */
    void save(String url, String user, String token) {
        if (!token.isEmpty()) PasswordSafe.getInstance().setPassword(attributes(url, user), token);
        saved.url = url;
        saved.user = user;
    }

    /** The address is part of the key, so the token of one server is never sent to another. "Jenkins CI" is the first name of the plugin; a new one would lose stored tokens. */
    private static CredentialAttributes attributes(String url, String user) {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("Jenkins CI", url), user);
    }
}
