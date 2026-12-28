package com.maslonka.jenkins;

import com.intellij.testFramework.ApplicationRule;
import org.junit.ClassRule;
import org.junit.Test;

import java.net.http.HttpClient;
import java.util.Comparator;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Reads a real server, only with GET: set JENKINS_LIVE_URL, JENKINS_LIVE_USER, JENKINS_LIVE_TOKEN and JENKINS_LIVE_BUILDS ({@code job#number,…}). */
public class LiveServerTest {
    @ClassRule
    public static final ApplicationRule APPLICATION = new ApplicationRule();

    @Test
    public void readsARealServer() throws Exception {
        String url = System.getenv("JENKINS_LIVE_URL");
        assumeTrue(url != null);
        JenkinsClient client = new JenkinsClient(
            url.replaceAll("/+$", ""), System.getenv("JENKINS_LIVE_USER"), System.getenv("JENKINS_LIVE_TOKEN"), HttpClient.newHttpClient());
        assertFalse(client.user().isEmpty());
        List<String> views = client.views();
        long started = System.nanoTime();
        List<JobItem> jobs = client.jobs(views.getFirst());
        System.out.println("views=" + views.size() + ", jobs of the first one=" + jobs.size() + " in " + (System.nanoTime() - started) / 1_000_000 + " ms");
        assertFalse(jobs.isEmpty());
        for (String name : System.getenv("JENKINS_LIVE_BUILDS").split(",")) {
            int hash = name.lastIndexOf('#');
            read(client, new BuildRef(name.substring(0, hash), Integer.parseInt(name.substring(hash + 1))));
        }
    }

    private static void read(JenkinsClient client, BuildRef ref) throws JenkinsException {
        Build build = client.build(ref);
        BuildDetails details = client.details(ref);
        List<Stage> stages = client.stages(ref);
        System.out.println(ref + " " + build.status() + " " + Ui.duration(build.duration()) + ", parameters=" + client.parameters(ref.job()).size()
            + ", builds=" + client.builds(ref.job(), 25).size() + ", stages=" + stages.size() + ", tests=" + details.tests());
        System.out.println("  files=" + details.files().stream().map(it -> it.kind() + ":" + it.name()).toList());
        if (details.tests() != null && details.tests().failed() > 0) System.out.println("  failed tests=" + client.failedTests(ref).size());

        StageGrid grid = new StageGrid(client.runs(ref.job()));
        System.out.println("  stage view: " + grid.runs.size() + " builds, average " + Ui.duration(grid.average) + ", "
            + grid.columns.stream().map(it -> it.key().name() + " " + Ui.duration(it.average())).toList());

        LogSource.Piece whole = new BuildLog(client, ref, null).next();
        assertTrue(whole.done());
        LogRenderer.Chunk chunk = new LogRenderer().add(whole.text(), true);
        assertFalse("notes are removed", chunk.text().contains("ha:////") || chunk.text().contains("\u001b"));
        System.out.println("  log=" + chunk.text().lines().count() + " lines, errors=" + chunk.errors().size());

        Stage longest = stages.stream().filter(it -> it.status() != Status.SKIPPED).max(Comparator.comparingLong(Stage::duration)).orElse(null);
        if (longest == null) return;
        long started = System.nanoTime();
        LogSource.Piece log = new StageLog(client, ref, longest.id()).next();
        System.out.println("  stage '" + longest.name() + "': " + client.steps(ref, longest.id()).list().size() + " steps, "
            + log.text().lines().count() + " lines, done=" + log.done() + " in " + (System.nanoTime() - started) / 1_000_000 + " ms");
    }
}
