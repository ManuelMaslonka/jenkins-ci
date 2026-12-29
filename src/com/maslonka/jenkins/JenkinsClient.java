package com.maslonka.jenkins;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.util.net.JdkProxyProvider;
import com.intellij.util.net.ssl.CertificateManager;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Talks to one server. All methods wait for the answer, so they must not be called on the UI thread. */
final class JenkinsClient {
    private static final String BUILD = "number,result,building,timestamp";
    private static final String DETAILS = BUILD
        + ",displayName,description,duration,estimatedDuration,actions[causes[shortDescription],parameters[name,value]]";
    private static final String JOB = "name,fullName,lastBuild[" + BUILD + "]";

    // shortcut: folders are read three levels deep, load them on expand when somebody nests them deeper.
    private static final String JOBS = "jobs[" + JOB + ",jobs[" + JOB + ",jobs[" + JOB + "]]]";

    private static final Pattern QUEUE_ITEM = Pattern.compile("/queue/item/(\\d+)");
    private static final Duration TIMEOUT = Duration.ofMinutes(1);

    /** The next part of a log starts at {@code next}. */
    record LogPart(String text, long next, boolean more) {}

    /** {@code number} is null while the build waits for an executor; {@code why} says what it waits for. */
    record QueueItem(Integer number, String why, boolean cancelled) {}

    record Stages(Status status, List<Stage> list) {}

    /** The address without a slash at the end. */
    final String url;
    /** The value of the login header. It is only ever sent to {@link #url}. */
    final String authorization;
    private final HttpClient http;

    JenkinsClient(String url, String user, String token) {
        this(url, user, token, HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            // The token must not follow a redirect to another server.
            .followRedirects(HttpClient.Redirect.NEVER)
            .sslContext(CertificateManager.getInstance().getSslContext())
            .proxy(JdkProxyProvider.getInstance().getProxySelector())
            .build());
    }

    JenkinsClient(String url, String user, String token, HttpClient http) {
        this.url = url;
        this.authorization = "Basic " + Base64.getEncoder().encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8));
        this.http = http;
    }

    /** Whether the address belongs to this server, so that the token may be sent there. */
    boolean owns(String address) {
        URI own = URI.create(url);
        URI other;
        try {
            other = URI.create(address.replaceFirst("[?#].*", ""));
        } catch (IllegalArgumentException e) {
            return false;
        }
        String root = own.getPath() == null ? "" : own.getPath();
        String path = other.getPath() == null ? "" : other.getPath();
        return own.getScheme().equalsIgnoreCase(other.getScheme()) && own.getHost().equalsIgnoreCase(other.getHost())
            && port(own) == port(other) && (path.equals(root) || path.startsWith(root + "/"));
    }

    private static int port(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /** The name of the logged in user; fails when the token is wrong. */
    String user() throws JenkinsException {
        return JenkinsJson.text(json("/me/api/json", "fullName"), "fullName");
    }

    /** The names of the views with the one Jenkins opens by itself first. */
    List<String> views() throws JenkinsException {
        JsonObject json = json("/api/json", "views[name],primaryView[name]");
        List<String> names = new ArrayList<>(JenkinsJson.objects(json, "views").stream().map(it -> JenkinsJson.text(it, "name")).toList());
        JsonObject primary = JenkinsJson.object(json, "primaryView");
        if (primary != null && names.remove(JenkinsJson.text(primary, "name"))) names.addFirst(JenkinsJson.text(primary, "name"));
        return names;
    }

    List<JobItem> jobs(String view) throws JenkinsException {
        return JenkinsJson.jobs(json("/view/" + Urls.encode(view) + "/api/json", JOBS));
    }

    List<Build> builds(String job, int count) throws JenkinsException {
        JsonObject json = json(Urls.job(job) + "/api/json", "allBuilds[" + DETAILS + "]{0," + count + "}");
        return JenkinsJson.objects(json, "allBuilds").stream().map(it -> JenkinsJson.build(job, it)).toList();
    }

    Build build(BuildRef ref) throws JenkinsException {
        return JenkinsJson.build(ref.job(), json(ref.url() + "/api/json", DETAILS));
    }

    /** Empty for a job that is not a pipeline. */
    List<Stage> stages(BuildRef ref) throws JenkinsException {
        try {
            return JenkinsJson.stages(json(ref.url() + "/wfapi/describe", null), "stages");
        } catch (JenkinsException e) {
            if (e.status == 404) return List.of();
            throw e;
        }
    }

    /** The last builds of a pipeline with their stages, newest first. Jenkins decides how many, by default 10. Empty for other jobs. */
    List<Run> runs(String job) throws JenkinsException {
        try {
            return element(get(Urls.job(job) + "/wfapi/runs?fullStages=true", TIMEOUT)) instanceof JsonArray found ? JenkinsJson.runs(job, found) : List.of();
        } catch (JenkinsException e) {
            if (e.status == 404) return List.of();
            throw e;
        }
    }

    /** The state of a stage together with its steps. */
    Stages steps(BuildRef ref, String stage) throws JenkinsException {
        JsonObject json = json(ref.url() + "/execution/node/" + Urls.encode(stage) + "/wfapi/describe", null);
        return new Stages(Status.of(JenkinsJson.string(json, "status")), JenkinsJson.stages(json, "stageFlowNodes"));
    }

    BuildDetails details(BuildRef ref) throws JenkinsException {
        String items = "[items[commitId,msg,author[fullName]]]";
        JsonObject json = json(ref.url() + "/api/json",
            "artifacts[relativePath],changeSets" + items + ",changeSet" + items + ",actions[urlName,failCount,skipCount,totalCount]");
        return JenkinsJson.details(ref, json, text(get(ref.url() + "/", TIMEOUT)));
    }

    List<FailedTest> failedTests(BuildRef ref) throws JenkinsException {
        String suites = "suites[cases[className,name,status,errorDetails,errorStackTrace]]";
        return JenkinsJson.failedTests(json(ref.url() + "/testReport/api/json", suites + ",childReports[result[" + suites + "]]"));
    }

    /** The log from the position {@code start}: of one step, or of the whole build when {@code step} is null. */
    LogPart log(BuildRef ref, String step, long start) throws JenkinsException {
        String base = ref.url() + (step == null ? "" : "/execution/node/" + Urls.encode(step) + "/log");
        HttpResponse<String> response = send(get(base + "/logText/progressiveText?start=" + start, TIMEOUT), HttpResponse.BodyHandlers.ofString());
        long next = response.headers().firstValueAsLong("X-Text-Size").orElse(start);
        return new LogPart(response.body(), next, response.headers().firstValue("X-More-Data").orElse("").equals("true"));
    }

    /** About the last {@code bytes} of the log of a build, from the start of a line. The whole log can have many megabytes. */
    String logEnd(BuildRef ref, int bytes) throws JenkinsException {
        HttpResponse<InputStream> whole = send(get(ref.url() + "/logText/progressiveText?start=0", TIMEOUT), HttpResponse.BodyHandlers.ofInputStream());
        try {
            // Only the header matters, closing it stops the transfer.
            whole.body().close();
        } catch (IOException ignored) {
            // Nobody reads the rest.
        }
        long start = Math.max(0, whole.headers().firstValueAsLong("X-Text-Size").orElse(0) - bytes);
        String text = log(ref, null, start).text();
        return start == 0 ? text : text.substring(text.indexOf('\n') + 1);
    }

    List<Parameter> parameters(String job) throws JenkinsException {
        return JenkinsJson.parameters(
            json(Urls.job(job) + "/api/json", "property[parameterDefinitions[name,type,description,choices,defaultParameterValue[value]]]"));
    }

    /** Returns the id of the item in the build queue. */
    long start(String job, boolean parameterized, Map<String, String> values) throws JenkinsException {
        HttpResponse<String> response = post(Urls.job(job) + (parameterized ? "/buildWithParameters" : "/build"), values);
        Matcher item = QUEUE_ITEM.matcher(response.headers().firstValue("Location").orElse(""));
        if (!item.find()) throw new JenkinsException("Jenkins accepted the request but did not say which build it started.", 0);
        return Long.parseLong(item.group(1));
    }

    QueueItem queued(long id) throws JenkinsException {
        JsonObject item = json("/queue/item/" + id + "/api/json", "why,cancelled,executable[number]");
        JsonObject build = JenkinsJson.object(item, "executable");
        return new QueueItem(build == null ? null : (int) JenkinsJson.number(build, "number"), JenkinsJson.text(item, "why"), JenkinsJson.flag(item, "cancelled"));
    }

    void stop(BuildRef ref) throws JenkinsException {
        post(ref.url() + "/stop", Map.of());
    }

    List<PendingInput> inputs(BuildRef ref) throws JenkinsException {
        try {
            return element(get(ref.url() + "/wfapi/pendingInputActions", TIMEOUT)) instanceof JsonArray found ? JenkinsJson.inputs(found) : List.of();
        } catch (JenkinsException e) {
            if (e.status == 404) return List.of();
            throw e;
        }
    }

    void proceed(BuildRef ref, PendingInput input, Map<String, String> values) throws JenkinsException {
        JsonArray parameters = new JsonArray();
        for (Parameter parameter : input.parameters()) {
            String value = values.get(parameter.name());
            if (value == null) continue;
            JsonObject json = new JsonObject();
            json.addProperty("name", parameter.name());
            // Jenkins binds a boolean only from a real JSON boolean.
            if (parameter.type() == Parameter.Type.BOOLEAN) json.addProperty("value", Boolean.parseBoolean(value));
            else json.addProperty("value", value);
            parameters.add(json);
        }
        JsonObject form = new JsonObject();
        form.add("parameter", parameters);
        post(ref.url() + "/wfapi/inputSubmit?inputId=" + Urls.encode(input.id()), Map.of("json", form.toString()));
    }

    void abort(BuildRef ref, PendingInput input) throws JenkinsException {
        post(ref.url() + "/input/" + Urls.encode(input.id()) + "/abort", Map.of());
    }

    /** Writes next to the target first, so a broken download does not leave half a file or damage the old one. */
    void download(String path, Path target) throws JenkinsException, IOException {
        Path part = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".part");
        try {
            // Reports are zipped while they are sent, a large one takes minutes.
            send(get(path, Duration.ofMinutes(30)), HttpResponse.BodyHandlers.ofFile(part));
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private JsonObject json(String path, String tree) throws JenkinsException {
        HttpRequest request = get(tree == null ? path : path + "?tree=" + Urls.encode(tree), TIMEOUT);
        if (element(request) instanceof JsonObject json) return json;
        throw notJenkins(null);
    }

    private JsonElement element(HttpRequest request) throws JenkinsException {
        try {
            return JsonParser.parseString(text(request));
        } catch (JsonParseException e) {
            // Typically the login page of a proxy or a VPN.
            throw notJenkins(e);
        }
    }

    private JenkinsException notJenkins(Throwable cause) {
        return new JenkinsException(url + " did not answer like Jenkins. Check the address, the proxy and the VPN.", cause);
    }

    private String text(HttpRequest request) throws JenkinsException {
        return send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws JenkinsException {
        String body = form.entrySet().stream().map(it -> Urls.encode(it.getKey()) + "=" + Urls.encode(it.getValue())).collect(Collectors.joining("&"));
        HttpRequest request = request(path, TIMEOUT).header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest get(String path, Duration timeout) {
        return request(path, timeout).GET().build();
    }

    private HttpRequest.Builder request(String path, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(url + path)).timeout(timeout).header("Authorization", authorization);
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> body) throws JenkinsException {
        HttpResponse<T> response = await(http.sendAsync(request, body));
        int status = response.statusCode();
        // A changing request is answered by a redirect to the page a browser would show next.
        boolean ok = status >= 200 && status < 300 || status >= 300 && status < 400 && request.method().equals("POST");
        if (!ok) throw new JenkinsException(errorMessage(status), status);
        return response;
    }

    /** Gives up when the user cancels the progress this runs under. */
    private <T> T await(CompletableFuture<T> answer) throws JenkinsException {
        try {
            while (true) {
                try {
                    return answer.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    ProgressManager.checkCanceled();
                }
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
            throw new JenkinsException("Cannot reach " + URI.create(url).getHost() + ". Check the network and the VPN. (" + reason + ")", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JenkinsException("The request was interrupted.", e);
        } finally {
            answer.cancel(true);
        }
    }

    private static String errorMessage(int status) {
        if (status >= 300 && status < 400) return "Jenkins redirected to another address. Check the server address in Settings.";
        return switch (status) {
            case 401 -> "Jenkins rejected the user name or the API token.";
            case 403 -> "You do not have permission for this in Jenkins.";
            case 404 -> "Jenkins does not have this any more.";
            default -> "Jenkins answered with an error (HTTP " + status + ").";
        };
    }
}
