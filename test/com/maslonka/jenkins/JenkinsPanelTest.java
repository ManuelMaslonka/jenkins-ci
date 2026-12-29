package com.maslonka.jenkins;

import com.intellij.ide.ui.laf.darcula.DarculaLaf;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.IconLoader;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.LookAndFeel;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** Drives the whole tool window against a small server. The pictures in build/snapshots show the result. */
public class JenkinsPanelTest extends BasePlatformTestCase {
    private final long start = System.currentTimeMillis() - 200_000;
    private final List<String> posts = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newFixedThreadPool(4);
    private HttpServer server;
    private JenkinsPanel panel;
    private LookAndFeel lookAndFeel;

    private String stage(int id, String name, String status, int from, int seconds, int paused) {
        return """
            {"id":"%d","name":"%s","status":"%s","startTimeMillis":%d,"durationMillis":%d,"pauseDurationMillis":%d}"""
            .formatted(id, name, status, start + from * 1000L, seconds * 1000, paused * 1000);
    }

    private String build(int number, String result) {
        return """
            {"number":%1$d,"displayName":"#%1$d","result":%2$s,"building":%3$b,"timestamp":%4$d,"duration":190000,"estimatedDuration":240000,
             "actions":[{"causes":[{"shortDescription":"Started by user Jana Nová"}]},{"parameters":[{"name":"branch","value":"develop"}]}]}"""
            .formatted(number, result == null ? "null" : '"' + result + '"', result == null, start);
    }

    private String run(int number, String status, String... stages) {
        return """
            {"id":"%1$d","name":"#%1$d","status":"%2$s","startTimeMillis":%3$d,"durationMillis":190000,"stages":[%4$s]}"""
            .formatted(number, status, start - (8 - number) * 5_400_000L, String.join(",", stages));
    }

    private Map<String, String> answers() {
        Map<String, String> answers = new HashMap<>();
        answers.put("/api/json", "{\"primaryView\":{\"name\":\"all\"},\"views\":[{\"name\":\"TEAM\"},{\"name\":\"all\"}]}");
        answers.put("/view/all/api/json", """
            {"jobs":[{"name":"deploy","fullName":"deploy","lastBuild":%s},
             {"name":"app","fullName":"app","jobs":[{"name":"feature%%2Fx","fullName":"app/feature%%2Fx","lastBuild":%s}]}]}"""
            .formatted(build(8, null), build(3, "FAILURE")));
        answers.put("/job/deploy/api/json", "{\"allBuilds\":[" + build(8, null) + "," + build(7, "UNSTABLE") + "," + build(6, "FAILURE") + "," + build(5, "SUCCESS") + "]}");
        String[] running = {
            stage(1, "Checkout", "SUCCESS", 0, 20, 0), stage(2, "Build backend", "SUCCESS", 20, 120, 0), stage(3, "Build frontend", "FAILED", 22, 70, 0),
            stage(4, "Sync", "NOT_EXECUTED", 140, 0, 0), stage(5, "Approve release to production", "PAUSED_PENDING_INPUT", 142, 1, 0),
        };
        answers.put("/job/deploy/wfapi/runs", "[" + String.join(",",
            run(8, "PAUSED_PENDING_INPUT", running),
            run(7, "UNSTABLE", stage(1, "Checkout", "SUCCESS", 0, 18, 0), stage(2, "Build backend", "SUCCESS", 18, 131, 0), stage(3, "Build frontend", "UNSTABLE", 18, 66, 0),
                stage(4, "Sync", "SUCCESS", 150, 4, 0), stage(5, "Approve release to production", "SUCCESS", 154, 40, 38), stage(6, "Deploy", "IN_PROGRESS", 194, 1, 0)),
            run(6, "FAILED", stage(1, "Checkout", "SUCCESS", 0, 21, 0), stage(2, "Build backend", "FAILED", 21, 35, 0)),
            run(5, "SUCCESS", stage(1, "Checkout", "SUCCESS", 0, 19, 0), stage(2, "Build backend", "SUCCESS", 19, 125, 0), stage(3, "Build frontend", "SUCCESS", 19, 68, 0),
                stage(4, "Sync", "SUCCESS", 144, 5, 0), stage(5, "Approve release to production", "SUCCESS", 149, 12, 11), stage(6, "Deploy", "SUCCESS", 161, 29, 0))) + "]");
        answers.put("/job/deploy/8/wfapi/describe", "{\"status\":\"PAUSED_PENDING_INPUT\",\"stages\":[" + String.join(",", running) + "]}");
        answers.put("/job/deploy/8/execution/node/2/wfapi/describe", """
            {"status":"SUCCESS","stageFlowNodes":[{"id":"21","name":"Shell Script","parameterDescription":"mvn -B verify","status":"SUCCESS","startTimeMillis":%d,"durationMillis":100000}]}"""
            .formatted(start + 25_000));
        String nodes = "/job/deploy/7/execution/node/";
        answers.put(nodes + "5/wfapi/describe", """
            {"status":"SUCCESS","stageFlowNodes":[
              {"id":"51","name":"Wait for interactive input","status":"SUCCESS","startTimeMillis":%1$d,"durationMillis":38000},
              {"id":"52","name":"Print Message","parameterDescription":"Selected release type: 'major'.","status":"SUCCESS","startTimeMillis":%1$d,"durationMillis":7},
              {"id":"53","name":"Shell Script","parameterDescription":"npm run release","status":"SUCCESS","startTimeMillis":%1$d,"durationMillis":2100}]}""".formatted(start));
        answers.put(nodes + "51/log/logText/progressiveText", "Input requested\nApproved by Jana Nová\n");
        answers.put(nodes + "52/log/logText/progressiveText", "Selected release type: 'major'.\n");
        answers.put(nodes + "53/log/logText/progressiveText", "+ npm run release\nreleased 1.0.0\n".repeat(20));
        answers.put("/job/deploy/8/wfapi/pendingInputActions", """
            [{"id":"Go","message":"Deploy to AT?","proceedText":"Deploy","inputs":[{"type":"BooleanParameterDefinition","name":"restart","definition":{"defaultVal":true}}]}]""");
        answers.put("/job/deploy/8/api/json", "{\"artifacts\":[{\"relativePath\":\"target/app.zip\"}],\"actions\":[{\"urlName\":\"testReport\",\"failCount\":1,\"skipCount\":0,\"totalCount\":12}]}");
        answers.put("/job/deploy/8/", "<a href=\"/job/deploy/8/Playwright_20Report\" class=\"task-link\"><span class=\"task-link-text\">Playwright Report</span></a>");
        answers.put("/job/deploy/8/testReport/api/json", """
            {"suites":[{"cases":[{"className":"login.spec.ts","name":"logs in","status":"FAILED","errorDetails":"Timeout 30000ms exceeded"}]}]}""");
        answers.put("/job/deploy/8/logText/progressiveText", "[Pipeline] sh\n+ ./deploy.sh at\n\n[Pipeline] input\nWaiting for Jana\n");
        answers.put("/job/deploy/6/logText/progressiveText", "+ mvn -B verify\n[ERROR] There are test failures.\nFinished: FAILURE\n");
        return answers;
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        lookAndFeel = UIManager.getLookAndFeel();
        UIManager.setLookAndFeel(new DarculaLaf());
        IconLoader.activate();
        Map<String, String> answers = answers();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            if (exchange.getRequestMethod().equals("POST")) posts.add(exchange.getRequestURI().toString());
            String answer = answers.get(exchange.getRequestURI().getPath());
            byte[] bytes = answer == null ? new byte[0] : answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer == null ? 404 : 200, answer == null ? -1 : bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        save(url);
        panel = new JenkinsPanel(getProject());
        Disposer.register(getTestRootDisposable(), panel);
        panel.shown(true);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            IconLoader.deactivate();
            UIManager.setLookAndFeel(lookAndFeel);
            server.stop(0);
            threads.shutdownNow();
        } finally {
            super.tearDown();
        }
    }

    private static void save(String url) {
        PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> JenkinsSettings.get().save(url, "me", "secret")));
    }

    private void waitFor(String what, BooleanSupplier condition) {
        PlatformTestUtil.waitWithEventsDispatching(
            () -> "Timed out: " + what + "\n" + UIUtil.uiTraverser(panel).filter(JBLabel.class).map(JBLabel::getText).toList(), condition, 15);
    }

    private JBTable table(String name) {
        return UIUtil.uiTraverser(panel).filter(JBTable.class).filter(it -> name.equals(it.getAccessibleContext().getAccessibleName())).first();
    }

    private FlatTabs tabs() {
        return UIUtil.findComponentOfType(panel, FlatTabs.class);
    }

    private void openJob() {
        // Each of the two has a heading above it.
        waitFor("jobs", () -> panel.jobs.getRowCount() == 4);
        panel.jobs.setSelectionRow(3);
        waitFor("builds", () -> table("Builds").getRowCount() == 4);
        assertEquals("the newest build is selected", 0, table("Builds").getSelectedRow());
    }

    private void openSteps() {
        JBTable timeline = table("Stages");
        waitFor("stages", () -> timeline.getRowCount() == 5);
        timeline.setRowSelectionInterval(1, 1);
        timeline.getActionMap().get("openSteps").actionPerformed(null);
        waitFor("steps", () -> timeline.getRowCount() == 6 && timeline.getValueAt(2, 0).equals("Shell Script: mvn -B verify"));
        timeline.setRowSelectionInterval(2, 2);
    }

    public void testShowsJobsBuildsAndEverythingAboutABuildThatWaitsForInput() throws IOException {
        openJob();
        waitFor("input", () -> {
            List<EditorNotificationPanel> inputs = UIUtil.findComponentsOfType(panel, EditorNotificationPanel.class);
            return inputs.size() == 1 && "Deploy to AT?".equals(inputs.getFirst().getText());
        });
        waitFor("details", () -> tabs().getTitleAt(BuildPanel.TESTS).equals("Tests (1 failed)") && tabs().getTitleAt(BuildPanel.ARTIFACTS).equals("Artifacts (2)"));
        JTextArea tail = UIUtil.findComponentOfType(UIUtil.findComponentOfType(panel, LogTail.class), JTextArea.class);
        waitFor("the end of the log", () -> tail.getText().equals("+ ./deploy.sh at\nWaiting for Jana"));
        openSteps();
        snapshot("timeline");
        tabs().setSelectedIndex(BuildPanel.GRAPH);
        snapshot("graph");
        tabs().setSelectedIndex(BuildPanel.TESTS);
        waitFor("failed tests", () -> UIUtil.findComponentsOfType(tabs(), JBList.class).stream()
            .anyMatch(it -> it.getModel().getSize() == 1 && it.getModel().getElementAt(0) instanceof FailedTest));
        snapshot("tests");
        tabs().setSelectedIndex(BuildPanel.ARTIFACTS);
        snapshot("files");
        tabs().setSelectedIndex(BuildPanel.INFO);
        snapshot("info");
        // Only a person may start, answer or stop something.
        assertEmpty(posts);
    }

    public void testStageViewAndTheListOfBuildsSelectTheSameBuild() throws IOException {
        openJob();
        tabs().setSelectedIndex(BuildPanel.STAGES);
        JBTable cells = table("Stages of the last builds");
        waitFor("stage view", () -> cells.getRowCount() == 4 && cells.getColumnCount() == 6);
        assertEquals(0, cells.getSelectedRow());
        snapshot("stage-view");

        cells.changeSelection(1, 2, false, false);
        assertEquals(1, table("Builds").getSelectedRow());
        table("Builds").setRowSelectionInterval(2, 2);
        assertEquals(2, cells.getSelectedRow());
        assertNull("the build failed before this stage", cells.getValueAt(2, 5));

        long until = System.currentTimeMillis() + 5_500;
        waitFor("one refresh", () -> System.currentTimeMillis() > until);
        assertEquals(2, cells.getSelectedRow());
        assertEquals("the selected stage stays too", 2, cells.getSelectedColumn());
    }

    public void testTheFiltersHideBuildsUntilOneOfThemIsAskedFor() {
        openJob();
        panel.statusFilter.value(Status.FAILED);
        panel.filterBuilds();
        assertEquals(1, table("Builds").getRowCount());
        assertEquals("#6", table("Builds").getValueAt(0, 0));
        panel.branchFilter.value("main");
        panel.filterBuilds();
        assertEquals("all are from develop", 0, table("Builds").getRowCount());
        // As a notification does it.
        getProject().getMessageBus().syncPublisher(JenkinsProject.Selection.TOPIC).select(new BuildRef("deploy", 7));
        waitFor("the build", () -> table("Builds").getRowCount() == 4 && table("Builds").getSelectedRow() == 1);
        assertNull(panel.statusFilter.value());
    }

    public void testTheLogTabFollowsTheSelection() throws IOException {
        openJob();
        table("Builds").setRowSelectionInterval(2, 2);
        tabs().setSelectedIndex(BuildPanel.LOGS);
        LogPanel log = UIUtil.findComponentOfType(tabs(), LogPanel.class);
        waitFor("the log", () -> log.getContent() != null && EditorFactory.getInstance().getAllEditors()[0].getDocument().getText().contains("Finished: FAILURE"));
        snapshot("logs");
        table("Builds").setRowSelectionInterval(3, 3);
        assertNotSame("another build, another log", log, UIUtil.findComponentOfType(tabs(), LogPanel.class));
    }

    public void testTheSearchHidesOtherJobsButNotTheSelectedOne() {
        openJob();
        panel.search.setText("FEATURE");
        assertEquals("the folder is open, the selected job stays", 5, panel.jobs.getRowCount());
        assertEquals(4, table("Builds").getRowCount());
        panel.jobs.setSelectionRow(2);
        panel.search.setText("feature ");
        assertEquals(3, panel.jobs.getRowCount());
        // As a notification does it.
        getProject().getMessageBus().syncPublisher(JenkinsProject.Selection.TOPIC).select(new BuildRef("deploy", 7));
        waitFor("the build", () -> table("Builds").getRowCount() == 4 && table("Builds").getSelectedRow() == 1);
        assertEquals("", panel.search.getText());
    }

    public void testAClosedHeadingStaysClosedOverARefresh() {
        openJob();
        panel.jobs.collapseRow(0);
        assertEquals(3, panel.jobs.getRowCount());
        panel.search.setText("deploy");
        assertEquals("only the heading of what was found", 2, panel.jobs.getRowCount());
        panel.search.setText("");
        panel.jobs.collapseRow(0);
        panel.shown(false);
        panel.shown(true);
        PlatformTestUtil.waitWithEventsDispatching("the refresh", () -> panel.jobs.getRowCount() == 3, 5);
        panel.jobs.expandRow(0);
        assertEquals(4, panel.jobs.getRowCount());
    }

    public void testTheLogOfAStageJumpsToItsSteps() throws IOException {
        JenkinsClient client = new JenkinsClient("http://127.0.0.1:" + server.getAddress().getPort(), "me", "secret");
        LogPanel log = new LogPanel(getProject(), () -> new StageLog(client, new BuildRef("deploy", 7), "5"), () -> {});
        Disposer.register(getTestRootDisposable(), log);
        waitFor("steps", () -> UIUtil.findComponentOfType(log, JBList.class) != null);
        JBList<?> steps = UIUtil.findComponentOfType(log, JBList.class);
        assertEquals(3, steps.getModel().getSize());
        steps.setSelectedIndex(1);
        Editor editor = EditorFactory.getInstance().getAllEditors()[0];
        String text = editor.getDocument().getText();
        assertTrue(text.substring(editor.getCaretModel().getOffset()).startsWith("▶ Print Message: Selected release type: 'major'.\n"));
        snapshot("stage-log", log);
    }

    public void testKeepsTheSelectedStepWhileTheRunningBuildIsRefreshed() {
        openJob();
        openSteps();
        long until = System.currentTimeMillis() + 5_500;
        waitFor("one refresh", () -> System.currentTimeMillis() > until);
        assertEquals(6, table("Stages").getRowCount());
        assertEquals(2, table("Stages").getSelectedRow());
    }

    public void testConnectsAgainWhenItWasHiddenWhileConnecting() {
        String url = JenkinsSettings.get().getState().url;
        save("http://127.0.0.1:1");
        JenkinsPanel other = new JenkinsPanel(getProject());
        Disposer.register(getTestRootDisposable(), other);
        other.shown(true);
        waitFor("no connection", () -> other.jobs.getEmptyText().getText().startsWith("Cannot reach"));
        assertTrue("the message fits a narrow list", other.jobs.getEmptyText().getPreferredSize().width < JBUI.scale(290));

        save(url);
        ApplicationManager.getApplication().getMessageBus().syncPublisher(JenkinsSettings.Listener.TOPIC).changed();
        other.shown(false);
        other.shown(true);
        waitFor("jobs", () -> other.jobs.getRowCount() == 4);
    }

    private void snapshot(String name) throws IOException {
        snapshot(name, panel);
    }

    private static void snapshot(String name, JComponent panel) throws IOException {
        // Tables add their header and renderers do their layout only once they are part of a window.
        List<JBTable> tables = UIUtil.findComponentsOfType(panel, JBTable.class);
        tables.forEach(JBTable::addNotify);
        List<JBList> lists = UIUtil.findComponentsOfType(panel, JBList.class);
        lists.forEach(JBList::addNotify);
        panel.setSize(1290, 710);
        for (int i = 0; i < 3; i++) layout(panel);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        layout(panel);
        BufferedImage image = new BufferedImage(panel.getWidth() * 2, panel.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.scale(2, 2);
        panel.paint(graphics);
        graphics.dispose();
        tables.forEach(JBTable::removeNotify);
        lists.forEach(JBList::removeNotify);
        Path file = Path.of("build/snapshots/" + name + ".png");
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    private static void layout(Component component) {
        component.doLayout();
        if (component instanceof Container container) for (Component child : container.getComponents()) layout(child);
    }
}
