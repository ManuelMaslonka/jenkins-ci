package com.maslonka.jenkins;

import com.google.gson.JsonParser;
import com.intellij.openapi.util.io.NioFiles;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Talks to a small server that answers the way Jenkins and its pipeline-rest-api plugin do. */
public class JenkinsClientTest {
    private record Answer(int status, String body, Map<String, String> headers) {
        Answer(int status, String body) {
            this(status, body, Map.of());
        }
    }

    private record Request(String target, String query, String body) {}

    private static final String BASE = "/ci/job/app/job/feature%252Fx/7";

    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final BuildRef ref = new BuildRef("app/feature%2Fx", 7);
    private HttpServer server;
    private JenkinsClient client;

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            URI uri = exchange.getRequestURI();
            String target = exchange.getRequestMethod() + " " + uri.getRawPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(target, Objects.requireNonNullElse(uri.getRawQuery(), ""), body));
            boolean login = "Basic bWU6c2VjcmV0".equals(exchange.getRequestHeaders().getFirst("Authorization"));
            Answer answer = login ? answers.getOrDefault(target, new Answer(404, "<html>")) : new Answer(401, "");
            answer.headers().forEach(exchange.getResponseHeaders()::add);
            byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        client = client("secret");
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private JenkinsClient client(String token) {
        return new JenkinsClient("http://127.0.0.1:" + server.getAddress().getPort() + "/ci", "me", token, HttpClient.newHttpClient());
    }

    @Test
    public void startsAJobWithParametersAndFindsTheBuildInTheQueue() throws Exception {
        answers.put("POST /ci/job/app/job/feature%252Fx/buildWithParameters", new Answer(201, "", Map.of("Location", "http://other/queue/item/42/")));
        Map<String, String> values = new LinkedHashMap<>();
        values.put("branch", "feature/ž & co");
        values.put("dev", "true");
        assertEquals(42, client.start(ref.job(), true, values));
        assertEquals("branch=feature%2F%C5%BE%20%26%20co&dev=true", requests.getFirst().body());

        answers.put("GET /ci/queue/item/42/api/json", new Answer(200, "{\"why\":\"Waiting for next available executor\"}"));
        assertNull(client.queued(42).number());
        answers.put("GET /ci/queue/item/42/api/json", new Answer(200, "{\"why\":null,\"executable\":{\"number\":7}}"));
        assertEquals(Integer.valueOf(7), client.queued(42).number());
    }

    @Test
    public void startsAJobWithoutParameters() throws Exception {
        answers.put("POST /ci/job/plain/build", new Answer(303, "", Map.of("Location", "/ci/queue/item/5/")));
        assertEquals(5, client.start("plain", false, Map.of()));
    }

    @Test
    public void answersAPipelineThatWaitsForInput() throws Exception {
        answers.put("GET " + BASE + "/wfapi/pendingInputActions", new Answer(200, """
            [{"id":"A b","message":"Choose","proceedText":"Go","proceedUrl":"/x","abortUrl":"/y","inputs":[
              {"type":"ChoiceParameterDefinition","name":"Branch/Tag","description":"Pick<br/>one","definition":{"choices":["develop","master"],"defaultVal":"develop"}},
              {"type":"BooleanParameterDefinition","name":"dry","description":null,"definition":{"defaultVal":true}},
              {"type":"PasswordParameterDefinition","name":"pin","definition":{"defaultVal":"****"}}]}]"""));
        PendingInput input = client.inputs(ref).getFirst();
        assertEquals("Go", input.ok());
        assertEquals(List.of("develop", "master"), input.parameters().getFirst().choices());
        assertEquals(List.of("develop", "true", ""), input.parameters().stream().map(Parameter::defaultValue).toList());

        answers.put("POST " + BASE + "/wfapi/inputSubmit", new Answer(200, ""));
        client.proceed(ref, input, Map.of("Branch/Tag", "master", "dry", "false"));
        Request sent = requests.getLast();
        assertEquals("inputId=A%20b", sent.query());
        String form = URLDecoder.decode(sent.body().substring("json=".length()), StandardCharsets.UTF_8);
        // Jenkins binds a boolean only from a real JSON boolean.
        assertEquals("[{\"name\":\"Branch/Tag\",\"value\":\"master\"},{\"name\":\"dry\",\"value\":false}]",
            JsonParser.parseString(form).getAsJsonObject().get("parameter").toString());

        answers.put("POST " + BASE + "/input/A%20b/abort", new Answer(302, "", Map.of("Location", "/ci/")));
        client.abort(ref, input);
        assertEquals("POST " + BASE + "/input/A%20b/abort", requests.getLast().target());
    }

    @Test
    public void stopsABuild() throws Exception {
        answers.put("POST " + BASE + "/stop", new Answer(302, "", Map.of("Location", "http://elsewhere/")));
        client.stop(ref);
        // The redirect is not followed: the token would leave the server with it.
        assertEquals(1, requests.size());
    }

    private static String steps(String status) {
        return """
            {"status":"%1$s","stageFlowNodes":[{"id":"1","name":"Shell Script","parameterDescription":"npm ci","status":"SUCCESS"},{"id":"2","name":"Echo","status":"%1$s"}]}
            """.formatted(status);
    }

    @Test
    public void readsAStageLogStepByStepAndContinuesARunningOne() throws Exception {
        String nodes = "GET " + BASE + "/execution/node/";
        answers.put(nodes + "9/wfapi/describe", new Answer(200, steps("IN_PROGRESS")));
        answers.put(nodes + "1/log/logText/progressiveText", new Answer(200, "one", Map.of("X-Text-Size", "3")));
        answers.put(nodes + "2/log/logText/progressiveText", new Answer(200, "two\n", Map.of("X-Text-Size", "4", "X-More-Data", "true")));
        StageLog log = new StageLog(client, ref, "9");
        LogSource.Piece first = log.next();
        String mark = LogRenderer.STEP_MARK;
        assertEquals(mark + "Shell Script: npm ci\none\n" + mark + "Echo\ntwo\n", first.text());
        assertEquals(List.of("Shell Script: npm ci", "Echo"), first.steps().stream().map(Stage::title).toList());
        assertFalse(first.done());

        answers.put(nodes + "9/wfapi/describe", new Answer(200, steps("SUCCESS")));
        answers.put(nodes + "2/log/logText/progressiveText", new Answer(200, "three\n", Map.of("X-Text-Size", "10")));
        LogSource.Piece second = log.next();
        assertEquals("start=4", requests.getLast().query());
        assertEquals("three\n", second.text());
        assertTrue(second.done());
    }

    @Test
    public void readsOnlyTheEndOfALongLog() throws Exception {
        answers.put("GET " + BASE + "/logText/progressiveText", new Answer(200, "half a line\nlast\n", Map.of("X-Text-Size", "5000000")));
        assertEquals("last\n", client.logEnd(ref, 100));
        assertEquals("start=4999900", requests.getLast().query());
        answers.put("GET " + BASE + "/logText/progressiveText", new Answer(200, "first\nlast\n", Map.of("X-Text-Size", "11")));
        assertEquals("a short one is complete", "first\nlast\n", client.logEnd(ref, 100));
    }

    @Test
    public void readsTheLastBuildsWithTheirStages() throws Exception {
        answers.put("GET /ci/job/app/job/feature%252Fx/wfapi/runs", new Answer(200, """
            [{"id":"7","name":"#7","status":"IN_PROGRESS","startTimeMillis":5,"durationMillis":90,"stages":[
              {"id":"3","name":"Approve","status":"SUCCESS","startTimeMillis":6,"durationMillis":80,"pauseDurationMillis":70}]}]"""));
        Run run = client.runs(ref.job()).getFirst();
        assertEquals(ref, run.ref());
        assertEquals(Status.RUNNING, run.status());
        assertEquals(10, run.stages().getFirst().working(0));
        assertEquals("fullStages=true", requests.getLast().query());
    }

    @Test
    public void aJobWithoutStagesIsNotAnError() throws Exception {
        assertEquals(List.of(), client.stages(ref));
        assertEquals(List.of(), client.runs("plain"));
    }

    @Test
    public void explainsARefusedLoginAndKeepsAnExistingFileWhenADownloadFails() throws Exception {
        JenkinsException refused = assertThrows(JenkinsException.class, () -> client("wrong").user());
        assertEquals(401, refused.status);

        Path folder = Files.createTempDirectory("jenkins-ci");
        try {
            Path target = Files.writeString(folder.resolve("report.zip"), "old");
            assertThrows(JenkinsException.class, () -> client.download("/none", target));
            assertEquals("old", Files.readString(target));
            answers.put("GET /ci/file", new Answer(200, "new"));
            client.download("/file", target);
            assertEquals("new", Files.readString(target));
            assertArrayEquals(new String[]{"report.zip"}, folder.toFile().list());
        } finally {
            NioFiles.deleteRecursively(folder);
        }
    }

    @Test
    public void theTokenBelongsToItsOwnServerOnly() {
        JenkinsClient client = new JenkinsClient("https://ci.example.com/jenkins", "me", "t", HttpClient.newHttpClient());
        assertTrue(client.owns("https://ci.example.com/jenkins/job/a/?x=1"));
        assertTrue(client.owns("https://CI.example.com:443/jenkins"));
        for (String other : List.of(
            "http://ci.example.com/jenkins/", "https://ci.example.com.evil.org/jenkins/", "https://ci.example.com/other/",
            "https://ci.example.com/jenkinsx", "https://ci.example.com:8443/jenkins/", "https://ci.example.com@evil.org/jenkins/", "data:text/html,x"
        )) assertFalse(other, client.owns(other));
    }
}
