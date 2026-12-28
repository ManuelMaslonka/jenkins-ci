package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.ide.util.treeView.TreeState;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.TableView;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.intellij.util.ui.tree.TreeUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JTable;
import javax.swing.JTree;
import javax.swing.ListSelectionModel;
import javax.swing.table.TableCellRenderer;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.event.ActionListener;
import java.awt.event.HierarchyEvent;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Jobs of a view on the left, builds of the selected job in the middle, its stages and the selected build on the right. */
final class JenkinsPanel extends SimpleToolWindowPanel implements Disposable {
    private static final int PAGE = 25;

    private final Project project;
    private final JenkinsSettings settings = JenkinsSettings.get();
    private final JenkinsProject service;
    private final ComboBox<String> views = new ComboBox<>();
    private final DefaultMutableTreeNode jobRoot = new DefaultMutableTreeNode();
    private final DefaultTreeModel jobModel = new DefaultTreeModel(jobRoot);
    final Tree jobs = new Tree(jobModel);
    private final ListTableModel<Build> buildModel = new ListTableModel<>(
        column("Build", Build::name, it -> it.status().icon()),
        column("Started", it -> DateFormatUtil.formatPrettyDateTime(it.started()), it -> null),
        column("Duration", JenkinsPanel::durationText, it -> null),
        column("Started by", Build::cause, it -> null)
    );
    private final TableView<Build> builds = new TableView<>(buildModel);
    private final ActionLink older = new ActionLink("Load older builds", (ActionListener) e -> loadOlder());
    private final JBLabel queue = new JBLabel();
    private final BuildPanel details;

    private final Loader jobPolling;
    private final Loader buildPolling;
    private JenkinsClient client;
    private boolean updating;
    private boolean visible;
    /** Whether the views of the current server are loaded. */
    private boolean connected;
    private String shownJob;
    private int count = PAGE;
    /** A build to select once the list contains it. */
    private BuildRef wanted;

    JenkinsPanel(Project project) {
        super(false, true);
        this.project = project;
        service = JenkinsProject.of(project);
        jobPolling = new Loader(project);
        buildPolling = new Loader(project);
        details = new BuildPanel(project, this::select);

        AnAction start = Ui.action("Build…", AllIcons.Actions.Execute, () -> runnable() != null, () -> startJob(Map.of()));
        AnAction again = Ui.action("Build Again…", AllIcons.Actions.Rerun, () -> build() != null && runnable() != null, () -> startJob(build().parameters()));
        AnAction stop = Ui.action("Stop Build", AllIcons.Actions.Suspend, () -> build() != null && build().status().active(), this::stop);
        AnAction log = Ui.action("Show Log", AllIcons.Actions.ToggleVisibility, () -> build() != null, this::showLog);
        AnAction refresh = Ui.action("Refresh", AllIcons.Actions.Refresh, () -> true, this::connect);
        AnAction jobPage = Ui.action("Open Job Page", AllIcons.General.Web, () -> client != null, () -> {
            JobItem job = job();
            Ui.openPage(project, client, job == null ? "/" : Urls.job(job.path()) + "/", job == null ? "Jenkins" : job.name());
        });
        AnAction buildPage = Ui.action("Open Build Page", AllIcons.General.Web, () -> build() != null, () ->
            Ui.openPage(project, client, build().ref().url() + "/", build().ref().toString()));
        DefaultActionGroup actions = new DefaultActionGroup(start, again, stop);
        actions.addSeparator();
        actions.addAll(log, jobPage, refresh);
        setToolbar(Ui.toolbar(this, actions));

        jobs.setRootVisible(false);
        jobs.setShowsRootHandles(true);
        jobs.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        jobs.setCellRenderer(new JobRenderer());
        jobs.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        jobs.getAccessibleContext().setAccessibleName("Jobs");
        jobs.addTreeSelectionListener(e -> {
            if (!updating) pollBuilds();
        });
        TreeUIHelper.getInstance().installTreeSpeedSearch(jobs, path -> {
            JobItem job = jobOf(path.getLastPathComponent());
            return job == null ? "" : job.name();
        }, true);
        PopupHandler.installPopupMenu(jobs, new DefaultActionGroup(start, jobPage), Ui.ID);

        builds.setShowGrid(false);
        builds.getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        builds.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        builds.getAccessibleContext().setAccessibleName("Builds");
        builds.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating) details.show(client, build());
        });
        int[] widths = {80, 125, 165, 140};
        for (int i = 0; i < widths.length; i++) builds.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        log.registerCustomShortcutSet(CommonShortcuts.ENTER, builds);
        PopupHandler.installPopupMenu(builds, new DefaultActionGroup(log, again, stop, buildPage), Ui.ID);
        Ui.onDoubleClick(builds, this::showLog);

        views.getAccessibleContext().setAccessibleName("View");
        views.addActionListener(e -> {
            if (updating) return;
            settings.getState().view = Objects.requireNonNullElse(views.getItem(), "");
            pollJobs();
        });
        older.setVisible(false);
        queue.setForeground(UIUtil.getContextHelpForeground());
        BorderLayoutPanel left = new BorderLayoutPanel().addToTop(views).addToCenter(ScrollPaneFactory.createScrollPane(jobs, true));
        left.setMinimumSize(JBUI.size(140, 0));
        BorderLayoutPanel below = new BorderLayoutPanel().addToLeft(older).addToRight(queue);
        below.setBorder(JBUI.Borders.empty(4, 8));
        OnePixelSplitter right = new OnePixelSplitter(false, "JenkinsCi.builds", 0.35f);
        right.setFirstComponent(new BorderLayoutPanel().addToCenter(ScrollPaneFactory.createScrollPane(builds, true)).addToBottom(below));
        right.setSecondComponent(details);
        OnePixelSplitter content = new OnePixelSplitter(false, "JenkinsCi.jobs", 0.2f);
        content.setFirstComponent(left);
        content.setSecondComponent(right);
        setContent(content);

        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) shown(isShowing());
        });
        ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(JenkinsSettings.Listener.TOPIC, (JenkinsSettings.Listener) this::connect);
        project.getMessageBus().connect(this).subscribe(JenkinsProject.Selection.TOPIC, (JenkinsProject.Selection) this::select);
        connect();
    }

    private static JobItem jobOf(Object node) {
        return node instanceof DefaultMutableTreeNode tree && tree.getUserObject() instanceof JobItem job ? job : null;
    }

    /** What is selected in the tree, null when nothing is. */
    private JobItem job() {
        TreePath path = jobs.getSelectionPath();
        return path == null ? null : jobOf(path.getLastPathComponent());
    }

    private String jobPath() {
        JobItem job = job();
        return job == null ? null : job.path();
    }

    /** The selected job unless it is a folder. */
    private JobItem runnable() {
        JobItem job = job();
        return job == null || job.children() != null ? null : job;
    }

    private Build build() {
        return builds.getSelectedObject();
    }

    /** Nothing is asked from the server while the tool window is hidden. */
    void shown(boolean now) {
        visible = now;
        if (!now) {
            jobPolling.cancel();
            buildPolling.cancel();
        } else if (connected) {
            pollJobs();
        } else {
            connect();
        }
    }

    private void connect() {
        connected = false;
        buildPolling.cancel();
        jobs.getEmptyText().setText("Connecting…");
        jobPolling.load(settings::client, found -> {
            // The same login keeps its client, so an open build does not have to load again.
            boolean same = found != null && client != null && found.url.equals(client.url) && found.authorization.equals(client.authorization);
            if (!same) client = found;
            if (client != null) {
                loadViews();
                return;
            }
            showJobs(List.of());
            jobs.getEmptyText().setText("No Jenkins server yet")
                .appendLine("Set it up", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, e -> Ui.configure(project));
        }, this::failure);
    }

    private void loadViews() {
        jobPolling.load(client::views, found -> {
            updating = true;
            String saved = settings.getState().view;
            views.removeAllItems();
            found.forEach(views::addItem);
            views.setSelectedItem(found.contains(saved) || found.isEmpty() ? saved : found.getFirst());
            updating = false;
            connected = true;
            pollJobs();
        }, this::failure);
    }

    /** Refreshes while the tool window is visible. */
    private void pollJobs() {
        String view = views.getItem();
        if (client == null || view == null || !visible) return;
        loadJobs(client, view);
        pollBuilds();
    }

    private void loadJobs(JenkinsClient client, String view) {
        jobPolling.load(() -> client.jobs(view), found -> {
            showJobs(found);
            jobs.getEmptyText().setText("This view has no jobs");
            jobPolling.after(30_000, () -> loadJobs(client, view));
        }, e -> {
            // A short outage does not take away what is already there.
            if (jobRoot.getChildCount() == 0) failure(e);
            jobPolling.after(30_000, () -> loadJobs(client, view));
        });
    }

    private void showJobs(List<JobItem> found) {
        TreeState state = TreeState.createOn(jobs, jobRoot);
        String selected = jobPath();
        updating = true;
        jobRoot.removeAllChildren();
        found.forEach(it -> jobRoot.add(node(it)));
        jobModel.reload();
        state.applyTo(jobs, jobRoot);
        if (selected != null && !selected.equals(jobPath())) selectJob(selected);
        updating = false;
        if (wanted != null && !wanted.job().equals(jobPath())) selectJob(wanted.job());
        else if (!Objects.equals(jobPath(), shownJob)) pollBuilds();
    }

    private static DefaultMutableTreeNode node(JobItem item) {
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(item, item.children() != null);
        if (item.children() != null) item.children().forEach(it -> node.add(node(it)));
        return node;
    }

    private void selectJob(String path) {
        for (TreeNode node : Collections.list(jobRoot.preorderEnumeration())) {
            JobItem job = jobOf(node);
            if (job != null && job.path().equals(path)) {
                TreeUtil.selectPath(jobs, new TreePath(((DefaultMutableTreeNode) node).getPath()));
                return;
            }
        }
    }

    private void select(BuildRef ref) {
        List<BuildRef> shown = buildModel.getItems().stream().map(Build::ref).toList();
        if (shown.contains(ref)) {
            int row = shown.indexOf(ref);
            builds.getSelectionModel().setSelectionInterval(row, row);
            builds.scrollRectToVisible(builds.getCellRect(row, 0, true));
            return;
        }
        wanted = ref;
        if (ref.job().equals(jobPath())) pollBuilds();
        else selectJob(ref.job());
    }

    private void pollBuilds() {
        buildPolling.cancel();
        JobItem job = runnable();
        String path = job == null ? null : job.path();
        if (!Objects.equals(path, shownJob)) {
            shownJob = path;
            count = PAGE;
            showBuilds(List.of());
        }
        if (path == null || client == null) {
            builds.getEmptyText().setText("Select a job to see its builds");
            return;
        }
        if (!visible) return;
        if (buildModel.getRowCount() == 0) builds.getEmptyText().setText("Loading builds…");
        loadBuilds(client, path, count);
    }

    private void loadBuilds(JenkinsClient client, String path, int count) {
        buildPolling.load(() -> client.builds(path, count), found -> {
            showBuilds(found);
            details.refreshRuns();
            older.setVisible(found.size() == count);
            builds.getEmptyText().setText("No builds yet");
            boolean active = found.stream().anyMatch(it -> it.status().active());
            buildPolling.after(active ? 4_000 : 20_000, () -> loadBuilds(client, path, count));
        }, e -> {
            Ui.message(builds.getEmptyText(), e.getMessage());
            buildPolling.after(20_000, () -> loadBuilds(client, path, count));
        });
    }

    private void showBuilds(List<Build> found) {
        List<BuildRef> refs = found.stream().map(Build::ref).toList();
        BuildRef target = refs.contains(wanted) ? wanted : null;
        if (target != null) wanted = null;
        BuildRef selected = target != null ? target : build() == null ? null : build().ref();
        updating = true;
        buildModel.setItems(found);
        if (found.isEmpty()) {
            older.setVisible(false);
        } else {
            // The newest build is what a job is usually opened for.
            int row = Math.max(0, refs.indexOf(selected));
            builds.getSelectionModel().setSelectionInterval(row, row);
            if (target != null) builds.scrollRectToVisible(builds.getCellRect(row, 0, true));
        }
        updating = false;
        details.show(client, build());
    }

    private void loadOlder() {
        count += PAGE;
        pollBuilds();
    }

    private void startJob(Map<String, String> previous) {
        JobItem job = runnable();
        JenkinsClient client = this.client;
        if (job == null || client == null) return;
        new Loader(project).load(() -> client.parameters(job.path()), parameters -> {
            // Files, credentials and the like need the form of Jenkins itself.
            if (parameters.stream().anyMatch(it -> it.type() == Parameter.Type.UNSUPPORTED)) {
                Ui.openPage(project, client, Urls.job(job.path()) + "/build?delay=0sec", job.name());
                return;
            }
            new ParameterDialog<>(project, "Build " + Urls.label(job.path()), "Build", null, parameters, previous,
                values -> client.start(job.path(), !parameters.isEmpty(), values),
                id -> service.follow(client, job.path(), id, why -> queue.setText(why == null ? "" : "Queued: " + why))
            ).show();
        }, e -> service.notify("Cannot start " + job.name(), e.getMessage(), NotificationType.ERROR));
    }

    private void stop() {
        JenkinsClient client = this.client;
        if (client == null || build() == null) return;
        BuildRef ref = build().ref();
        if (!MessageDialogBuilder.okCancel("Stop " + ref, "Stop this build?").yesText("Stop Build").noText("Close").ask(project)) return;
        new Loader(project).load(() -> {
            client.stop(ref);
            return null;
        }, done -> pollBuilds(), e -> service.notify("Cannot stop " + ref, e.getMessage(), NotificationType.ERROR));
    }

    private void showLog() {
        if (build() != null) details.showLog(build().ref(), null);
    }

    private void failure(JenkinsException e) {
        Ui.message(jobs.getEmptyText(), e.getMessage())
            .appendLine("Try again", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, event -> connect())
            .appendLine("Settings", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, event -> Ui.configure(project));
    }

    @Override
    public void dispose() {
        jobPolling.cancel();
        buildPolling.cancel();
        details.cancel();
    }

    private static String durationText(Build build) {
        if (!build.status().active()) return Ui.duration(build.duration());
        String passed = Ui.duration(System.currentTimeMillis() - build.started());
        return build.estimated() > 0 ? passed + " of about " + Ui.duration(build.estimated()) : passed;
    }

    private static ColumnInfo<Build, String> column(String name, Function<Build, String> text, Function<Build, Icon> icon) {
        return new ColumnInfo<>(name) {
            @Override
            public String valueOf(Build build) {
                return text.apply(build);
            }

            @Override
            public TableCellRenderer getRenderer(Build build) {
                return new ColoredTableCellRenderer() {
                    @Override
                    protected void customizeCellRenderer(@NotNull JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
                        setIcon(icon.apply(build));
                        // Extends the selection under the icon.
                        setFocusBorderAroundIcon(true);
                        append(String.valueOf(value));
                    }
                };
            }
        };
    }

    private static final class JobRenderer extends ColoredTreeCellRenderer {
        @Override
        public void customizeCellRenderer(@NotNull JTree tree, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            JobItem job = jobOf(value);
            if (job == null) return;
            JobItem.LastBuild last = job.last();
            setIcon(job.children() != null ? AllIcons.Nodes.Folder : (last == null ? Status.SKIPPED : last.status()).icon());
            append(job.name());
            if (last != null) {
                append("  #" + last.number() + ", " + DateFormatUtil.formatPrettyDateTime(last.started()), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            }
        }
    }
}
