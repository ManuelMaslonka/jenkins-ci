package com.maslonka.jenkins;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.util.messages.Topic;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Outlives the tabs of the tool window, so that a started build is still reported after they are closed. */
@Service(Service.Level.PROJECT)
public final class JenkinsProject {
    /** Asks the tool window to select a build. */
    interface Selection {
        @Topic.ProjectLevel
        Topic<Selection> TOPIC = Topic.create("Jenkins build to show", Selection.class);

        void select(BuildRef ref);
    }

    private record Progress(Build build, List<PendingInput> inputs) {}

    private final Project project;

    public JenkinsProject(Project project) {
        this.project = project;
    }

    static JenkinsProject of(Project project) {
        return project.getService(JenkinsProject.class);
    }

    /** Follows a build started here from the queue to its end. {@code queued} gets what it waits for, and null once it does not any more. */
    void follow(JenkinsClient client, String job, long queueId, Consumer<String> queued) {
        waitInQueue(new Loader(project), client, job, queueId, queued);
    }

    private void waitInQueue(Loader loader, JenkinsClient client, String job, long queueId, Consumer<String> queued) {
        retrying(loader, 20, () -> client.queued(queueId), item -> {
            if (item.number() == null && !item.cancelled()) {
                queued.accept(item.why());
                loader.after(2_000, () -> waitInQueue(loader, client, job, queueId, queued));
                return;
            }
            queued.accept(null);
            if (item.cancelled()) return;
            BuildRef ref = new BuildRef(job, item.number());
            select(ref);
            report(loader, client, ref, new HashSet<>());
        }, e -> {
            queued.accept(null);
            notify(Urls.label(job) + " was started, but cannot be followed", e.getMessage(), NotificationType.WARNING);
        });
    }

    private void report(Loader loader, JenkinsClient client, BuildRef ref, Set<String> asked) {
        retrying(loader, 20, () -> {
            Build build = client.build(ref);
            return new Progress(build, build.status().active() ? client.inputs(ref) : List.of());
        }, progress -> {
            Build build = progress.build();
            if (!build.status().active()) {
                NotificationType type = build.status() == Status.SUCCESS ? NotificationType.INFORMATION : NotificationType.WARNING;
                notify(ref + ": " + build.status().text, "Finished in " + Ui.duration(build.duration()), type, "Show", () -> show(ref));
                return;
            }
            for (PendingInput input : progress.inputs()) {
                if (asked.add(input.id())) notify(ref + " waits for input", input.message(), NotificationType.INFORMATION, "Answer…", () -> {
                    show(ref);
                    answer(client, ref, input);
                });
            }
            loader.after(5_000, () -> report(loader, client, ref, asked));
        }, e -> notify(ref + " cannot be followed any more", e.getMessage(), NotificationType.WARNING));
    }

    /** A VPN that drops for a moment must not end the watching of a long build. */
    private static <T> void retrying(Loader loader, int left, Loader.Call<T> call, Consumer<T> done, Consumer<JenkinsException> failed) {
        loader.load(call, done, e -> {
            boolean refused = e.status != 0 && e.status < 500;
            if (refused || left == 0) failed.accept(e);
            else loader.after(15_000, () -> retrying(loader, left - 1, call, done, failed));
        });
    }

    private void select(BuildRef ref) {
        project.getMessageBus().syncPublisher(Selection.TOPIC).select(ref);
    }

    private void show(BuildRef ref) {
        ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow(Ui.ID);
        if (toolWindow != null) toolWindow.activate(() -> select(ref));
    }

    void answer(JenkinsClient client, BuildRef ref, PendingInput input) {
        if (!input.supported()) {
            Ui.openPage(project, client, ref.url() + "/input/", ref.toString());
            return;
        }
        new ParameterDialog<Void>(project, ref.toString(), input.ok(), input.message(), input.parameters(), Map.of(), values -> {
            client.proceed(ref, input, values);
            return null;
        }, done -> {}).show();
    }

    void notify(String title, String text, NotificationType type) {
        create(title, text, type).notify(project);
    }

    void notify(String title, String text, NotificationType type, String action, Runnable perform) {
        create(title, text, type).addAction(NotificationAction.createSimpleExpiring(action, perform)).notify(project);
    }

    private static Notification create(String title, String text, NotificationType type) {
        return NotificationGroupManager.getInstance().getNotificationGroup(Ui.ID)
            .createNotification(StringUtil.escapeXmlEntities(title), StringUtil.escapeXmlEntities(text), type);
    }
}
