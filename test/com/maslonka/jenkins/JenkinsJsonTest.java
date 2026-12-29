package com.maslonka.jenkins;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class JenkinsJsonTest {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    public void readsJobsWithTheBranchesOfAMultibranchProject() {
        List<JobItem> jobs = JenkinsJson.jobs(json("""
            {"jobs":[
              {"_class":"org.jenkinsci.plugins.workflow.multibranch.WorkflowMultiBranchProject","name":"app","fullName":"app","jobs":[{"name":"feature%2Fx","fullName":"app/feature%2Fx","lastBuild":{"number":3,"result":"FAILURE","building":false,"timestamp":5}}]},
              {"name":"new","fullName":"new","lastBuild":null},
              {"name":"busy","fullName":"busy","lastBuild":{"number":1,"result":"UNSTABLE","building":true,"timestamp":5}}]}"""));
        JobItem branch = jobs.get(0).children().getFirst();
        assertEquals("feature/x", branch.name());
        assertEquals(Kind.BRANCH, branch.kind());
        assertEquals(Kind.BUILD, jobs.get(0).kind());
        assertEquals("/job/app/job/feature%252Fx", Urls.job(branch.path()));
        assertEquals(Status.FAILED, branch.last().status());
        assertNull(jobs.get(1).children());
        assertNull(jobs.get(1).last());
        // Jenkins sets the result while the build still runs.
        assertEquals(Status.RUNNING, jobs.get(2).last().status());
    }

    @Test
    public void readsFromTheNameWhatAJobIsFor() {
        assertEquals(Kind.BUILD, Kind.of("shop_gui_build"));
        assertEquals(Kind.DEPLOY, Kind.of("shop_manual_deploy_at"));
        assertEquals(Kind.RELEASE, Kind.of("shop_gui_RELEASE_SYNC"));
        assertEquals(Kind.TEST, Kind.of("shop-crm_qa_periodic_e2e_integration_CRM"));
        assertEquals(Kind.DEPLOY, Kind.of("ShopDeployProd"));
        assertEquals("only whole words count", Kind.OTHER, Kind.of("latest_rebuilding"));
        assertEquals(Kind.OTHER, Kind.of("shop_restart_microservices"));
        assertEquals(Kind.FOLDER, JenkinsJson.jobs(json("""
            {"jobs":[{"_class":"com.cloudbees.hudson.plugins.folder.Folder","name":"team","jobs":[]}]}""")).getFirst().kind());
    }

    @Test
    public void readsWhoStartedABuildAndWithWhat() {
        Build build = JenkinsJson.build("app", json("""
            {"number":4,"result":null,"building":true,"timestamp":1,"duration":0,"estimatedDuration":9,"displayName":"#4","description":null,
             "actions":[{},{"causes":[{"shortDescription":"Started by user Jana"}]},{"parameters":[{"name":"branch","value":"develop"},{"name":"dev","value":true},{"name":"secret"}]}]}"""));
        assertEquals("Jana", build.cause());
        assertEquals(Map.of("branch", "develop", "dev", "true", "secret", ""), build.parameters());
        assertEquals(Status.RUNNING, build.status());
    }

    @Test
    public void readsParameterDefinitions() {
        List<Parameter> parameters = JenkinsJson.parameters(json("""
            {"property":[{},{"parameterDefinitions":[
              {"name":"branch","type":"StringParameterDefinition","description":"A <b>branch</b><br/>to build","defaultParameterValue":{"value":"develop"}},
              {"name":"dev","type":"BooleanParameterDefinition","defaultParameterValue":{"value":false}},
              {"name":"env","type":"ChoiceParameterDefinition","choices":["a","b"],"defaultParameterValue":{"value":"a"}},
              {"name":"file","type":"FileParameterDefinition"},
              {"name":"tag","type":"PT_TAG","choices":["1","2"]}]}]}"""));
        assertEquals(
            List.of(Parameter.Type.STRING, Parameter.Type.BOOLEAN, Parameter.Type.CHOICE, Parameter.Type.UNSUPPORTED, Parameter.Type.CHOICE),
            parameters.stream().map(Parameter::type).toList());
        assertEquals(List.of("develop", "false", "a", "", ""), parameters.stream().map(Parameter::defaultValue).toList());
        assertFalse(parameters.getFirst().description().contains("<"));
    }

    private static String link(String path, String text) {
        return """
            <div class="task"><span><a data-task-post="" href="%s" class="task-link task-link-no-confirm "><span class="task-icon-link"><svg><title/></svg></span><span class="task-link-text">%s</span></a></span></div>
            """.formatted(path, text);
    }

    @Test
    public void findsReportsAndPagesInTheMenuOfABuild() {
        String page = link("/job/app/12/console", "Console Output") + link("/job/app/12/Playwright_20Report", "Playwright Report")
            + link("/job/app/12/Playwright_20Report", "Playwright Report") + link("/ci/job/app/12/replay", "Replay &amp; more")
            + link("/job/app/11/", "Previous Build") + "<a href=\"/job/app/12/hidden\">x</a>";
        BuildDetails details = JenkinsJson.details(new BuildRef("app", 12), json("""
            {"artifacts":[{"relativePath":"target/a b.zip"}],"changeSets":[{"items":[{"commitId":"abc","msg":"Fix","author":{"fullName":"Jana"}}]}],
             "actions":[{},{"urlName":"testReport","failCount":2,"skipCount":1,"totalCount":9}]}"""), page);
        List<BuildFile> files = details.files();
        assertEquals(List.of("Playwright Report", "target/a b.zip", "Replay & more"), files.stream().map(BuildFile::name).toList());
        assertEquals("/job/app/12/Playwright_20Report/*zip*/Playwright_20Report.zip", files.get(0).downloadPath());
        assertEquals("a b.zip", files.get(1).downloadName());
        assertEquals("/job/app/12/replay", files.get(2).path());
        assertEquals(new BuildDetails.TestCounts(2, 1, 9), details.tests());
        assertEquals(List.of(new BuildDetails.Change("abc", "Fix", "Jana")), details.changes());
    }

    @Test
    public void keepsOnlyFailedTests() {
        List<FailedTest> tests = JenkinsJson.failedTests(json("""
            {"suites":[{"cases":[{"className":"A","name":"ok","status":"PASSED"},{"className":"A","name":"bad","status":"REGRESSION","errorDetails":"boom","errorStackTrace":"at x"}]}],
             "childReports":[{"result":{"suites":[{"cases":[{"className":"B","name":"old","status":"FAILED"}]}]}}]}"""));
        assertEquals(List.of(new FailedTest("bad", "A", "boom\n\nat x"), new FailedTest("old", "B", "")), tests);
    }

    @Test
    public void acceptsOnlyTheAddressOfAServer() {
        assertEquals("https://ci.example.com/jenkins", Urls.server(" https://ci.example.com/jenkins/ "));
        for (String wrong : List.of("ci.example.com", "ftp://ci.example.com", "https://me:token@ci.example.com", "https://", "")) {
            assertNull(wrong, Urls.server(wrong));
        }
    }

    @Test
    public void formatsDurations() {
        assertEquals("57ms", Ui.duration(57));
        assertEquals("3m 38s", Ui.duration(218_653));
    }
}
