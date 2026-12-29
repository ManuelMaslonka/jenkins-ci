package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.util.treeView.TreeState;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ClientProperty;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.render.RenderingUtil;
import com.intellij.ui.table.TableView;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.intellij.util.ui.tree.TreeUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.JViewport;
import javax.swing.ListSelectionModel;
import javax.swing.ToolTipManager;
import javax.swing.event.DocumentEvent;
import javax.swing.table.TableCellRenderer;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.ActionListener;
import java.awt.event.HierarchyEvent;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.function.Function;

/** Jobs of a view on the left, builds of the selected job in the middle, its stages and the selected build on the right. */
final class JenkinsPanel extends SimpleToolWindowPanel implements Disposable {
    private static final int PAGE = 25;

    private final Project project;
    private final JenkinsSettings settings = JenkinsSettings.get();
    private final JenkinsProject service;
    private List<String> views = List.of();
    private String view;
    private final DefaultMutableTreeNode jobRoot = new DefaultMutableTreeNode();
    private final DefaultTreeModel jobModel = new DefaultTreeModel(jobRoot);
    final Tree jobs = new JobTree(jobModel);
    final SearchTextField search = new SearchTextField(false);
    /** All of the view, the tree may show fewer. */
    private List<JobItem> loadedJobs = List.of();
    private final ListTableModel<Build> buildModel = new ListTableModel<>(
        new ColumnInfo<Build, String>("Run / branch") {
            @Override
            public String valueOf(Build build) {
                return build.name();
            }

            @Override
            public TableCellRenderer getRenderer(Build build) {
                return buildRenderer;
            }
        },
        column("Started", true, it -> Ui.when(it.started())),
        column("Duration", false, it -> Ui.duration(it.time(System.currentTimeMillis())))
    );
    private final Cell cell = new Cell();
    private final TableCellRenderer buildRenderer = (_, _, selected, _, row, _) -> run(builds().getItem(row), selected);
    /** All that were asked for, the table may show fewer. */
    private List<Build> loadedBuilds = List.of();
    final FilterBox<String> branchFilter = new FilterBox<>("All branches",
        () -> loadedBuilds.stream().map(Build::branch).filter(it -> !it.isEmpty()).distinct().sorted().toList(), it -> it, this::filterBuilds);
    final FilterBox<Status> statusFilter = new FilterBox<>("All statuses",
        () -> List.of(Status.RUNNING, Status.SUCCESS, Status.UNSTABLE, Status.FAILED, Status.ABORTED), it -> it.text, this::filterBuilds);
    private final JBLabel buildCount = Ui.caption("");
    private final TableView<Build> builds = new TableView<>(buildModel);
    private final ActionLink older = new ActionLink("Load older builds", (ActionListener) e -> loadOlder());
    private final JBLabel queue = new JBLabel();
    /** The view above its jobs. */
    private final JBLabel viewName = Ui.caption("");
    private final Desk desk;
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
        super(true, true);
        this.project = project;
        service = JenkinsProject.of(project);
        jobPolling = new Loader(project);
        buildPolling = new Loader(project);
        details = new BuildPanel(project, this::select);

        AnAction start = Ui.tool("Run", Look.icon("run"), Look.GREEN, () -> runnable() != null, () -> startJob(Map.of()));
        AnAction again = Ui.tool("Rerun", Look.icon("rerun"), null, () -> build() != null && runnable() != null, () -> startJob(build().parameters()));
        AnAction stop = Ui.tool("Stop", Look.icon("stop"), Look.RED, () -> build() != null && build().status().active(), this::stop);
        AnAction log = Ui.tool("Logs", AllIcons.Debugger.Console, null, () -> build() != null, this::showLog);
        AnAction refresh = Ui.tool("Refresh", Look.icon("rerun"), null, () -> true, this::connect);
        AnAction jobPage = Ui.action("Open Job Page", AllIcons.General.Web, () -> client != null, () -> {
            JobItem job = job();
            Ui.openPage(project, client, job == null ? "/" : Urls.job(job.path()) + "/", job == null ? "Jenkins" : job.name());
        });
        AnAction buildPage = Ui.action("Open Build Page", AllIcons.General.Web, () -> build() != null, () ->
            Ui.openPage(project, client, build().ref().url() + "/", build().ref().toString()));
        AnAction browser = Ui.tool("Open in browser", Look.icon("external"), null, () -> client != null, () ->
            BrowserUtil.browse(client.url + (build() != null ? build().ref().url() : job() != null ? Urls.job(job().path()) : "") + "/"));
        AnAction server = Ui.tool("Settings", AllIcons.General.Settings, null, () -> true, () -> Ui.configure(project));
        DefaultActionGroup actions = new DefaultActionGroup(start, again, stop);
        actions.addSeparator();
        actions.addAll(refresh, log, browser);
        actions.addSeparator();
        actions.add(server);

        jobs.setRootVisible(false);
        jobs.setRowHeight(JBUI.scale(32));
        jobs.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        jobs.setCellRenderer(new JobRenderer());
        jobs.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        jobs.getAccessibleContext().setAccessibleName("Jobs");
        jobs.addTreeSelectionListener(e -> {
            if (!updating) pollBuilds();
        });
        search.getTextEditor().getEmptyText().setText("Find jobs…");
        search.getTextEditor().getAccessibleContext().setAccessibleName("Find a job");
        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                filterJobs();
                if (!search.getText().isBlank()) TreeUtil.expandAll(jobs);
            }
        });
        TreeUIHelper.getInstance().installTreeSpeedSearch(jobs, path -> {
            JobItem job = jobOf(path.getLastPathComponent());
            return job == null ? "" : job.name();
        }, true);
        PopupHandler.installPopupMenu(jobs, new DefaultActionGroup(start, jobPage), Ui.ID);

        ToolTipManager.sharedInstance().registerComponent(jobs);

        FlatHeader.install(builds, 14, false);
        builds.setRowHeight(JBUI.scale(50));
        builds.getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        builds.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        builds.getAccessibleContext().setAccessibleName("Builds");
        builds.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !updating) details.show(client, build());
        });
        int[] widths = {230, 90, 90};
        for (int i = 0; i < widths.length; i++) builds.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        log.registerCustomShortcutSet(CommonShortcuts.ENTER, builds);
        PopupHandler.installPopupMenu(builds, new DefaultActionGroup(log, again, stop, buildPage), Ui.ID);
        Ui.onDoubleClick(builds, this::showLog);

        ActionGroup menu = new ActionGroup() {
            @Override
            public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
                List<AnAction> all = new ArrayList<>();
                for (String each : views) all.add(Ui.action(each, each.equals(view) ? AllIcons.Actions.Checked : null, () -> true, () -> choose(each)));
                all.addAll(List.of(Separator.getInstance(), start, jobPage, refresh, server));
                return all.toArray(AnAction.EMPTY_ARRAY);
            }
        };
        older.setVisible(false);
        queue.setForeground(Look.GRAY);
        JScrollPane jobScroll = ScrollPaneFactory.createScrollPane(jobs, true);
        // The states stay on the right, so moving the picture is not enough.
        jobScroll.getViewport().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        BorderLayoutPanel left = new BorderLayoutPanel()
            .addToTop(new BorderLayoutPanel().addToTop(Ui.heading("Jobs", Desk.more(menu, "Views and actions"))).addToCenter(Ui.spaced(search)).addToBottom(viewName))
            .addToCenter(jobScroll);
        left.setMinimumSize(JBUI.size(140, 0));
        BorderLayoutPanel below = new BorderLayoutPanel().addToLeft(older).addToRight(queue);
        below.setBorder(JBUI.Borders.empty(4, 8));
        viewName.setBorder(JBUI.Borders.empty(4, 14, 8, 8));
        JPanel filters = new JPanel(new GridLayout(1, 2, JBUI.scale(8), 0));
        filters.add(branchFilter);
        filters.add(statusFilter);
        buildCount.setFont(JBUI.Fonts.smallFont().asBold());
        BorderLayoutPanel above = new BorderLayoutPanel().addToTop(Ui.heading("Run history", buildCount)).addToCenter(Ui.spaced(filters));
        above.setBorder(JBUI.Borders.customLineBottom(Look.LINE));
        BorderLayoutPanel middle = new BorderLayoutPanel().addToTop(above).addToCenter(ScrollPaneFactory.createScrollPane(builds, true)).addToBottom(below);
        middle.setMinimumSize(JBUI.size(220, 0));
        OnePixelSplitter right = new OnePixelSplitter(false, "JenkinsCi.builds", 0.3f);
        right.setFirstComponent(middle);
        right.setSecondComponent(details);
        OnePixelSplitter content = new OnePixelSplitter(false, "JenkinsCi.jobs", 0.175f);
        content.setFirstComponent(left);
        content.setSecondComponent(right);
        desk = new Desk(project, Ui.toolbar(this, true, actions), content);
        setContent(desk);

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
        desk.connection("Connecting…", Look.GRAY);
        jobPolling.load(settings::client, found -> {
            // The same login keeps its client, so an open build does not have to load again.
            boolean same = found != null && client != null && found.url.equals(client.url) && found.authorization.equals(client.authorization);
            if (!same) client = found;
            if (client != null) {
                loadViews();
                return;
            }
            showJobs(List.of());
            desk.connection("Not connected", Look.GRAY);
            jobs.getEmptyText().setText("No Jenkins server yet")
                .appendLine("Set it up", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, e -> Ui.configure(project));
        }, this::failure);
    }

    private void loadViews() {
        jobPolling.load(client::views, found -> {
            String saved = settings.getState().view;
            views = found;
            view = found.contains(saved) || found.isEmpty() ? saved : found.getFirst();
            connected = true;
            pollJobs();
        }, this::failure);
    }

    private void choose(String chosen) {
        view = chosen;
        settings.getState().view = chosen;
        pollJobs();
    }

    /** Refreshes while the tool window is visible. */
    private void pollJobs() {
        if (client == null || view == null || !visible) return;
        viewName.setText((view + " / jobs").toUpperCase(Locale.ROOT));
        loadJobs(client, view);
        pollBuilds();
    }

    private void loadJobs(JenkinsClient client, String view) {
        jobPolling.load(() -> client.jobs(view), found -> {
            showJobs(found);
            desk.connected(URI.create(client.url).getHost());
            showFooter();
            jobs.getEmptyText().setText("This view has no jobs");
            jobPolling.after(30_000, () -> loadJobs(client, view));
        }, e -> {
            desk.connection("Not connected", Look.RED);
            // A short outage does not take away what is already there.
            if (jobRoot.getChildCount() == 0) failure(e);
            jobPolling.after(30_000, () -> loadJobs(client, view));
        });
    }

    private void showJobs(List<JobItem> found) {
        loadedJobs = found;
        // Without folders and headings there is nothing to open.
        jobs.setShowsRootHandles(hasHeadings() || found.stream().anyMatch(it -> it.children() != null));
        filterJobs();
    }

    /** The jobs whose name has {@code text}, with their folders. The one with the path {@code keep} always stays. */
    static List<JobItem> matching(List<JobItem> jobs, String text, String keep) {
        return jobs.stream().flatMap(it -> {
            if (StringUtil.containsIgnoreCase(it.name(), text)) return Stream.of(it);
            List<JobItem> below = it.children() == null ? List.of() : matching(it.children(), text, keep);
            if (below.isEmpty() && !it.path().equals(keep)) return Stream.empty();
            return Stream.of(it.children() == null ? it : new JobItem(it.path(), it.name(), it.kind(), below, it.last()));
        }).toList();
    }

    /** Jobs of one kind need no heading. */
    private boolean hasHeadings() {
        return loadedJobs.stream().map(JobItem::kind).distinct().count() > 1;
    }

    private static Kind headingOf(Object node) {
        return node instanceof DefaultMutableTreeNode tree && tree.getUserObject() instanceof Kind kind ? kind : null;
    }

    private void filterJobs() {
        TreeState state = TreeState.createOn(jobs, jobRoot);
        String selected = jobPath();
        updating = true;
        List<Kind> before = Collections.list(jobRoot.children()).stream().map(JenkinsPanel::headingOf).toList();
        jobRoot.removeAllChildren();
        List<JobItem> found = matching(loadedJobs, search.getText().trim(), selected);
        if (hasHeadings()) {
            for (Kind kind : Kind.values()) {
                DefaultMutableTreeNode heading = new DefaultMutableTreeNode(kind);
                found.stream().filter(it -> it.kind() == kind).forEach(it -> heading.add(node(it)));
                if (heading.getChildCount() > 0) jobRoot.add(heading);
            }
        } else {
            found.forEach(it -> jobRoot.add(node(it)));
        }
        jobModel.reload();
        state.applyTo(jobs, jobRoot);
        // A heading is open until somebody closes it.
        for (TreeNode node : Collections.list(jobRoot.children())) {
            if (headingOf(node) != null && !before.contains(headingOf(node))) jobs.expandPath(new TreePath(jobModel.getPathToRoot(node)));
        }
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
        // The job may be hidden by the search.
        if (!ref.job().equals(jobPath()) && !search.getText().isEmpty()) search.setText("");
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
            // Another job has other branches.
            branchFilter.value(null);
            older.setVisible(false);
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
            older.setVisible(found.size() == count);
            showBuilds(found);
            showFooter();
            details.refreshRuns();
            boolean active = found.stream().anyMatch(it -> it.status().active());
            buildPolling.after(active ? 4_000 : 20_000, () -> loadBuilds(client, path, count));
        }, e -> {
            Ui.message(builds.getEmptyText(), e.getMessage());
            buildPolling.after(20_000, () -> loadBuilds(client, path, count));
        });
    }

    private void showFooter() {
        desk.footer("Jenkins" + (job() == null ? "" : " · " + job().name()), "Updated " + DateFormatUtil.formatTime(System.currentTimeMillis()));
    }

    private void showBuilds(List<Build> found) {
        loadedBuilds = found;
        filterBuilds();
    }

    private boolean passes(Build build) {
        String branch = branchFilter.value();
        Status status = statusFilter.value();
        return (branch == null || branch.equals(build.branch())) && (status == null || status == build.status());
    }

    void filterBuilds() {
        // Somebody asked for a build the filters hide.
        if (loadedBuilds.stream().anyMatch(it -> it.ref().equals(wanted) && !passes(it))) branchFilter.value(null);
        if (loadedBuilds.stream().anyMatch(it -> it.ref().equals(wanted) && !passes(it))) statusFilter.value(null);
        List<Build> found = loadedBuilds.stream().filter(this::passes).toList();
        builds.getEmptyText().setText(loadedBuilds.isEmpty() ? "No builds yet" : "None of the last " + loadedBuilds.size() + " builds is like this");
        // The filters and the older pages are why it can be fewer than there are.
        buildCount.setText(found.isEmpty() ? "" : found.size() + (older.isVisible() ? "+" : "") + (found.size() == 1 ? " run" : " runs"));
        List<BuildRef> refs = found.stream().map(Build::ref).toList();
        BuildRef target = refs.contains(wanted) ? wanted : null;
        if (target != null) wanted = null;
        BuildRef selected = target != null ? target : build() == null ? null : build().ref();
        updating = true;
        buildModel.setItems(found);
        if (!found.isEmpty()) {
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
                id -> service.follow(client, job.path(), id, why -> {
                    queue.setIcon(why == null ? null : Status.icon("queued"));
                    queue.setText(why == null ? "" : "Queued: " + why);
                })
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
        desk.connection("Not connected", Look.RED);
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

    private static ColumnInfo<Build, String> column(String name, boolean gray, Function<Build, String> text) {
        Cell cell = new Cell();
        TableCellRenderer renderer = (table, value, selected, _, _, _) -> {
            cell.start((JComponent) table, selected);
            String content = String.valueOf(value);
            return (gray ? cell.add(content, Look.GRAY, JBUI.Fonts.smallFont()) : cell.plain(content)).done(null);
        };
        return new ColumnInfo<>(name) {
            @Override
            public String valueOf(Build build) {
                return text.apply(build);
            }

            @Override
            public TableCellRenderer getRenderer(Build build) {
                return renderer;
            }
        };
    }

    private ListTableModel<Build> builds() {
        return buildModel;
    }

    /** A build: its name and state above the branch, or above who started it when it has none. */
    private Cell run(Build build, boolean selected) {
        String branch = build.branch();
        boolean estimate = build.status().active() && build.estimated() > 0;
        return cell.start(builds, selected).bar().left(14).front(build.status().icon()).bold(build.name() + " ").gray(build.status().text.toLowerCase(Locale.ROOT))
            .below(branch.isEmpty() ? AllIcons.General.User : AllIcons.Vcs.Branch, branch.isEmpty() ? build.cause() : branch)
            .done(Ui.html(build.status().text + (build.cause().isEmpty() ? "" : ". " + build.cause()) + (estimate ? ". Usually takes " + Ui.duration(build.estimated()) : "")));
    }

    private static final class JobRenderer extends ColoredTreeCellRenderer {
        private static final SimpleTextAttributes HEADING = new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD | SimpleTextAttributes.STYLE_SMALLER, Look.GRAY);

        @Override
        public void customizeCellRenderer(@NotNull JTree tree, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
            Kind heading = headingOf(value);
            if (heading != null) {
                append(heading.text.toUpperCase(Locale.ROOT), HEADING);
                append("  " + ((TreeNode) value).getChildCount(), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
                return;
            }
            JobItem job = jobOf(value);
            if (job == null) return;
            JobItem.LastBuild last = job.last();
            setIcon(job.kind().icon());
            setIconTextGap(JBUI.scale(8));
            append(job.name());
            setToolTipText(last == null ? null : "Last build: #" + last.number() + ", " + last.status().text + ", " + DateFormatUtil.formatPrettyDateTime(last.started()));
        }
    }

    /** Shows on the right how the last build of each job ended, and a line between the kinds of jobs. */
    private static final class JobTree extends Tree {
        JobTree(DefaultTreeModel model) {
            super(model);
            Supplier<Color> selected = () -> Look.SELECTED;
            ClientProperty.put(this, RenderingUtil.CUSTOM_SELECTION_BACKGROUND, selected);
        }

        @Override
        public void paint(Graphics g) {
            super.paint(g);
            Rectangle shown = getVisibleRect();
            for (int row = Math.max(0, getClosestRowForLocation(shown.x, shown.y)); row < getRowCount(); row++) {
                Rectangle bounds = getRowBounds(row);
                if (bounds == null || bounds.y > shown.y + shown.height) return;
                Object node = getPathForRow(row).getLastPathComponent();
                if (row > 0 && headingOf(node) != null) {
                    g.setColor(Look.LINE);
                    g.fillRect(shown.x, bounds.y, shown.width, JBUI.scale(1));
                }
                JobItem job = jobOf(node);
                if (job == null || job.children() != null || job.last() == null) continue;
                Icon icon = job.last().status().icon();
                int x = shown.x + shown.width - icon.getIconWidth() - JBUI.scale(22);
                int y = bounds.y + (bounds.height - icon.getIconHeight()) / 2;
                if (bounds.x + bounds.width > x) {
                    // A long name ends before the icon.
                    g.setColor(isRowSelected(row) ? Look.SELECTED : getBackground());
                    g.fillRect(x - JBUI.scale(4), bounds.y + JBUI.scale(2), icon.getIconWidth() + JBUI.scale(8), bounds.height - JBUI.scale(4));
                }
                icon.paintIcon(this, g, x, y);
            }
        }
    }
}
