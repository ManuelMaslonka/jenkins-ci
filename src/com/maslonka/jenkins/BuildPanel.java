package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.VerticalFlowLayout;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The last builds of the job stage by stage, and everything about the selected one: timeline, failed tests, files and what it was started with. */
final class BuildPanel extends BorderLayoutPanel {
    private static final int STAGES = 0;
    private static final int TESTS = 2;
    private static final int FILES = 3;
    private static final Set<String> VIEWABLE =
        Set.of("html", "htm", "txt", "log", "json", "xml", "yml", "yaml", "md", "csv", "pdf", "png", "jpg", "jpeg", "svg", "gif");

    private record Progress(List<Stage> stages, List<PendingInput> inputs) {}

    private final Project project;
    private final JenkinsProject service;
    private final JBLabel title = new JBLabel();
    private final JBLabel summary = new JBLabel();
    private final JPanel inputs = new JPanel(new VerticalFlowLayout(0, 0));
    private final JBTabbedPane tabs = new JBTabbedPane();
    private final StageView stageView;
    private final Timeline timeline = new Timeline(this::loadSteps);
    private final DefaultListModel<FailedTest> testModel = new DefaultListModel<>();
    private final JBList<FailedTest> tests = new JBList<>(testModel);
    private final JBTextArea testMessage = new JBTextArea();
    private final DefaultListModel<BuildFile> fileModel = new DefaultListModel<>();
    private final JBList<BuildFile> files = new JBList<>(fileModel);
    private final JBTextArea info = new JBTextArea();

    private final Loader runs;
    private final Loader progress;
    private final Loader detailsLoad;
    private final Loader testLoad;
    private JenkinsClient client;
    private Build build;
    private BuildDetails details;
    private List<PendingInput> shownInputs = List.of();
    /** The job the Stage View belongs to. */
    private String job;
    /** Whether the stages and the details were loaded after the build ended, so that nothing changes any more. */
    private boolean finalStages;
    private boolean finalDetails;
    private BuildRef testsOf;

    /** {@code select} gets a build that was clicked in the Stage View. */
    BuildPanel(Project project, Consumer<BuildRef> select) {
        this.project = project;
        service = JenkinsProject.of(project);
        runs = new Loader(project);
        progress = new Loader(project);
        detailsLoad = new Loader(project);
        testLoad = new Loader(project);
        stageView = new StageView(select, this::showLog);
        title.setFont(JBUI.Fonts.label().asBold());
        summary.setForeground(UIUtil.getContextHelpForeground());
        setMinimumSize(JBUI.size(200, 0));

        tabs.addTab("Stage View", stageView.component);
        tabs.addTab("Timeline", timelineTab());
        tabs.addTab("Tests", testTab());
        tabs.addTab("Files", fileTab());
        tabs.addTab("Info", infoTab());
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedIndex() == TESTS) loadTests();
            refreshRuns();
        });
        BorderLayoutPanel header = new BorderLayoutPanel(0, 4).addToTop(title).addToCenter(summary);
        header.setBorder(JBUI.Borders.empty(8, 12));
        addToTop(new BorderLayoutPanel().addToTop(header).addToCenter(inputs));
        addToCenter(tabs);
        show(null, null);
    }

    private JComponent timelineTab() {
        AnAction log = Ui.action("Show Log", AllIcons.Actions.ToggleVisibility, () -> timeline.selected() != null, this::showSelectedLog);
        log.registerCustomShortcutSet(CommonShortcuts.ENTER, timeline.table);
        PopupHandler.installPopupMenu(timeline.table, new DefaultActionGroup(log), Ui.ID);
        Ui.onDoubleClick(timeline.table, this::showSelectedLog);
        return ScrollPaneFactory.createScrollPane(timeline.table, true);
    }

    private JComponent testTab() {
        testMessage.setEditable(false);
        tests.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tests.getAccessibleContext().setAccessibleName("Failed tests");
        tests.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(@NotNull JList<? extends FailedTest> list, FailedTest value, int index, boolean selected, boolean hasFocus) {
                setIcon(Status.FAILED.icon());
                append(value.name());
                append("  " + value.group(), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            }
        });
        tests.addListSelectionListener(e -> {
            FailedTest test = tests.getSelectedValue();
            testMessage.setText(test == null ? "" : test.message());
            testMessage.setCaretPosition(0);
        });
        OnePixelSplitter content = new OnePixelSplitter(false, "JenkinsCi.tests", 0.5f);
        content.setFirstComponent(ScrollPaneFactory.createScrollPane(tests, true));
        content.setSecondComponent(ScrollPaneFactory.createScrollPane(testMessage, true));
        return withToolbar(content, Ui.action("Open Test Report", AllIcons.General.Web, () -> details != null && details.tests() != null, () ->
            Ui.openPage(project, client, build.ref().url() + "/testReport/", build.ref().toString())));
    }

    private JComponent fileTab() {
        files.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        files.getAccessibleContext().setAccessibleName("Reports and artifacts");
        files.setCellRenderer(new ColoredListCellRenderer<>() {
            @Override
            protected void customizeCellRenderer(@NotNull JList<? extends BuildFile> list, BuildFile value, int index, boolean selected, boolean hasFocus) {
                setIcon(switch (value.kind()) {
                    case REPORT -> AllIcons.FileTypes.Html;
                    case ARTIFACT -> AllIcons.FileTypes.Archive;
                    case PAGE -> AllIcons.General.Web;
                });
                append(value.name());
                if (value.kind() == BuildFile.Kind.PAGE) append("  Jenkins page", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
            }
        });
        AnAction open = Ui.action("Open", AllIcons.Actions.Preview, () -> files.getSelectedValue() != null, this::openFile);
        open.registerCustomShortcutSet(CommonShortcuts.ENTER, files);
        AnAction download = Ui.action("Download…", AllIcons.Actions.Download, () -> {
            BuildFile file = files.getSelectedValue();
            return file != null && file.kind() != BuildFile.Kind.PAGE;
        }, this::download);
        PopupHandler.installPopupMenu(files, new DefaultActionGroup(open, download), Ui.ID);
        Ui.onDoubleClick(files, this::openFile);
        return withToolbar(ScrollPaneFactory.createScrollPane(files, true), open, download);
    }

    private JComponent infoTab() {
        info.setEditable(false);
        info.setLineWrap(true);
        info.setWrapStyleWord(true);
        info.setBorder(JBUI.Borders.empty(8, 12));
        return ScrollPaneFactory.createScrollPane(info, true);
    }

    private static JComponent withToolbar(JComponent content, AnAction... actions) {
        return new BorderLayoutPanel().addToLeft(Ui.toolbar(content, new DefaultActionGroup(actions))).addToCenter(content);
    }

    /** Called again with a fresh {@code build} on every refresh of the list. Both are null when nothing is selected. */
    void show(JenkinsClient client, Build build) {
        boolean sameServer = client == this.client;
        boolean same = sameServer && build != null && this.build != null && build.ref().equals(this.build.ref());
        this.client = client;
        this.build = build;
        showHeader();
        showJob(build == null ? null : build.ref().job(), sameServer);
        stageView.select(build == null ? null : build.ref());
        if (!same) forget();
        if (build == null || client == null) {
            timeline.message("Select a build to see its stages");
            return;
        }
        BuildRef ref = build.ref();
        boolean active = build.status().active();
        // A slow answer of the same build is worth waiting for, otherwise a slow server would never show anything.
        if (!finalStages && !progress.active()) {
            if (!same) timeline.message("Loading stages…");
            progress.load(() -> new Progress(client.stages(ref), active ? client.inputs(ref) : List.of()), found -> {
                finalStages = !active;
                timeline.show(this.build, found.stages());
                timeline.message(active ? "No stages yet" : "This build has no stages. Its log is in the toolbar.");
                // Steps are added while their stage runs.
                timeline.expanded().stream().filter(it -> it.status().active()).forEach(this::loadSteps);
                showInputs(found.inputs());
            }, e -> timeline.message(e.getMessage()));
        }
        if (!finalDetails && !detailsLoad.active()) {
            detailsLoad.load(() -> client.details(ref), found -> {
                finalDetails = !active;
                details = found;
                showDetails();
                if (tabs.getSelectedIndex() == TESTS) loadTests();
            }, e -> {
                if (details == null) Ui.message(tests.getEmptyText(), e.getMessage());
            });
        }
    }

    private void forget() {
        for (Loader loader : List.of(progress, detailsLoad, testLoad)) loader.cancel();
        finalStages = false;
        finalDetails = false;
        details = null;
        timeline.show(null, List.of());
        testModel.clear();
        testsOf = null;
        fileModel.clear();
        showInputs(List.of());
        showDetails();
    }

    private void showJob(String job, boolean sameServer) {
        if (sameServer && Objects.equals(job, this.job)) return;
        this.job = job;
        runs.cancel();
        stageView.show(List.of(), null);
        stageView.message(job == null ? "Select a job to see its last builds" : "Loading stages…");
        refreshRuns();
    }

    /** Loads the Stage View, but only while somebody can see it. */
    void refreshRuns() {
        JenkinsClient client = this.client;
        String job = this.job;
        if (client == null || job == null || tabs.getSelectedIndex() != STAGES || runs.active()) return;
        runs.load(() -> client.runs(job), found -> {
            stageView.show(found, build == null ? null : build.ref());
            stageView.message("The last builds of this job have no stages");
        }, e -> stageView.message(e.getMessage()));
    }

    private void loadSteps(Stage stage) {
        JenkinsClient client = this.client;
        if (client == null || build == null) return;
        BuildRef ref = build.ref();
        new Loader(project).load(() -> client.steps(ref, stage.id()).list(), steps -> {
            if (build != null && build.ref().equals(ref)) timeline.showSteps(stage.id(), steps);
        }, e -> failure("Cannot load the steps", e));
    }

    private void showHeader() {
        if (build == null) {
            title.setIcon(null);
            title.setText("");
            summary.setText("");
            return;
        }
        // The core API only knows that such a build runs.
        Status status = shownInputs.isEmpty() ? build.status() : Status.WAITING;
        title.setIcon(status.icon());
        title.setText(Urls.label(build.ref().job()) + " " + build.name());
        title.setToolTipText(StringUtil.escapeXmlEntities(title.getText()));
        long time = build.status().active() ? System.currentTimeMillis() - build.started() : build.duration();
        String description = build.description() == null ? "" : StringUtil.removeHtmlTags(build.description());
        summary.setText(Stream.of(status.text, Ui.duration(time), build.cause(), description).filter(it -> !it.isEmpty()).collect(Collectors.joining(" · ")));
    }

    private void showInputs(List<PendingInput> found) {
        // Rebuilding the buttons under the mouse would swallow clicks.
        if (found.equals(shownInputs)) return;
        shownInputs = found;
        showHeader();
        inputs.removeAll();
        for (PendingInput input : found) {
            JenkinsClient client = this.client;
            BuildRef ref = build.ref();
            EditorNotificationPanel panel = new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);
            panel.setText(input.message());
            panel.createActionLabel(input.parameters().isEmpty() ? input.ok() : "Answer…", () -> service.answer(client, ref, input));
            panel.createActionLabel("Abort", () -> abort(client, ref, input));
            inputs.add(panel);
        }
        inputs.revalidate();
        inputs.repaint();
    }

    private void abort(JenkinsClient client, BuildRef ref, PendingInput input) {
        boolean sure = MessageDialogBuilder.okCancel("Abort " + ref, "Answer \"" + input.message() + "\" with Abort?").yesText("Abort").noText("Close").ask(project);
        if (sure) new Loader(project).load(() -> {
            client.abort(ref, input);
            return null;
        }, done -> {}, e -> failure("Abort failed", e));
    }

    private void showDetails() {
        BuildDetails.TestCounts counts = details == null ? null : details.tests();
        tabs.setTitleAt(TESTS, counts == null ? "Tests" : counts.failed() > 0 ? "Tests (" + counts.failed() + " failed)" : "Tests (" + counts.total() + ")");
        tests.getEmptyText().setText(
            build == null ? "" : details == null ? "Loading…"
                : counts == null ? "This build has no test results"
                : counts.failed() == 0 ? "All " + counts.total() + " tests passed, " + counts.skipped() + " skipped"
                : "Loading failed tests…");
        List<BuildFile> found = details == null ? List.of() : details.files();
        long own = found.stream().filter(it -> it.kind() != BuildFile.Kind.PAGE).count();
        tabs.setTitleAt(FILES, own == 0 ? "Files" : "Files (" + own + ")");
        if (!found.equals(Collections.list(fileModel.elements()))) {
            fileModel.clear();
            found.forEach(fileModel::addElement);
        }
        String text = infoText();
        if (!info.getText().equals(text)) {
            info.setText(text);
            info.setCaretPosition(0);
        }
    }

    private String infoText() {
        if (build == null) return "";
        List<String> lines = new ArrayList<>();
        lines.add("Started by: " + (build.cause().isEmpty() ? "unknown" : build.cause()));
        if (!build.parameters().isEmpty()) lines.add("\nParameters");
        build.parameters().forEach((name, value) -> lines.add("  " + name + " = " + value));
        List<BuildDetails.Change> changes = details == null ? List.of() : details.changes();
        if (!changes.isEmpty()) lines.add("\nChanges");
        for (BuildDetails.Change change : changes) {
            lines.add("  " + StringUtil.first(change.commit(), 8, false) + "  " + change.message() + "  (" + change.author() + ")");
        }
        return String.join("\n", lines);
    }

    private void loadTests() {
        if (client == null || build == null || details == null || details.tests() == null || details.tests().failed() == 0) return;
        JenkinsClient client = this.client;
        BuildRef ref = build.ref();
        if (ref.equals(testsOf) || testLoad.active()) return;
        boolean complete = !build.status().active();
        testLoad.load(() -> client.failedTests(ref), failed -> {
            testModel.clear();
            failed.forEach(testModel::addElement);
            testsOf = complete ? ref : null;
        }, e -> Ui.message(tests.getEmptyText(), e.getMessage()));
    }

    private void showSelectedLog() {
        Timeline.Row row = timeline.selected();
        if (row == null) return;
        if (row.owner() == null) showLog(build.ref(), row.stage());
        else openLog(build.ref(), row.stage().id(), row.stage().name(), true);
    }

    /** The log of a stage, or of the whole build when {@code stage} is null. */
    void showLog(BuildRef ref, Stage stage) {
        if (stage == null) openLog(ref, null, null, false);
        else openLog(ref, stage.id(), stage.name(), false);
    }

    /** {@code node} is a stage or a step, null means the whole build. */
    private void openLog(BuildRef ref, String node, String name, boolean step) {
        JenkinsClient client = this.client;
        String path = node == null ? ref.url() : ref.url() + "/execution/node/" + Urls.encode(node);
        String page = step ? path + "/log/" : ref.url() + "/console";
        Ui.openTab(project, path + "@log", node == null ? ref.toString() : name + " #" + ref.number(), () -> new LogPanel(
            project,
            () -> node == null || step ? new BuildLog(client, ref, node) : new StageLog(client, ref, node),
            () -> Ui.openPage(project, client, page, ref.toString())
        ));
    }

    private void openFile() {
        BuildFile file = files.getSelectedValue();
        if (file == null) return;
        boolean artifact = file.kind() == BuildFile.Kind.ARTIFACT;
        String extension = file.path().substring(file.path().lastIndexOf('.') + 1).toLowerCase();
        // The browser cannot show archives and programs.
        if (artifact && !VIEWABLE.contains(extension)) download();
        else Ui.openPage(project, client, file.path() + (artifact ? "" : "/"), file.name() + " #" + build.ref().number());
    }

    private void download() {
        BuildFile file = files.getSelectedValue();
        JenkinsClient client = this.client;
        if (file == null || client == null) return;
        String name = file.downloadName();
        VirtualFileWrapper chosen = FileChooserFactory.getInstance()
            .createSaveFileDialog(new FileSaverDescriptor("Download " + file.name(), ""), project).save(name);
        if (chosen == null) return;
        Path target = chosen.getFile().toPath();
        new Task.Backgroundable(project, "Downloading " + name, true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    client.download(file.downloadPath(), target);
                    service.notify("Downloaded " + name, target.toString(), NotificationType.INFORMATION,
                        RevealFileAction.getActionName(), () -> RevealFileAction.openFile(target));
                } catch (JenkinsException | IOException e) {
                    service.notify("Download failed", String.valueOf(e.getMessage()), NotificationType.ERROR);
                }
            }
        }.queue();
    }

    private void failure(String title, JenkinsException e) {
        service.notify(title, e.getMessage(), NotificationType.ERROR);
    }

    void cancel() {
        for (Loader loader : List.of(runs, progress, detailsLoad, testLoad)) loader.cancel();
    }
}
