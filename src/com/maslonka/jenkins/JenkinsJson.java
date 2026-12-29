package com.maslonka.jenkins;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.util.text.StringUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Turns the answers of Jenkins into the model. */
final class JenkinsJson {
    private static final Pattern LINK = Pattern.compile("<a\\b[^>]*>.*?</a>", Pattern.DOTALL);
    private static final Pattern HREF = Pattern.compile("href=\"([^\"]+)\"");
    private static final Pattern LINK_TEXT = Pattern.compile("class=\"task-link-text\"[^>]*>(.*?)</span>", Pattern.DOTALL);
    private static final Pattern ESCAPED = Pattern.compile("_[0-9a-f]{2}");

    /** What the tool window shows by itself. */
    private static final Set<String> COVERED = Set.of("console", "changes", "testReport", "confirmDelete");

    private JenkinsJson() {}

    static List<JobItem> jobs(JsonObject json) {
        boolean branches = multibranch(json);
        return objects(json, "jobs").stream().map(job -> {
            String name = text(job, "name");
            String path = string(job, "fullName");
            JsonObject last = object(job, "lastBuild");
            return new JobItem(
                path == null ? name : path,
                Urls.label(name),
                branches ? Kind.BRANCH : kind(name, job),
                job.has("jobs") ? jobs(job) : null,
                last == null ? null : new JobItem.LastBuild((int) number(last, "number"), buildStatus(last), number(last, "timestamp"))
            );
        }).toList();
    }

    private static boolean multibranch(JsonObject json) {
        String type = string(json, "_class");
        return type != null && type.contains("MultiBranch");
    }

    /** A multibranch project whose name does not say more builds the branches of a repository. */
    private static Kind kind(String name, JsonObject job) {
        Kind kind = Kind.of(name);
        if (kind != Kind.OTHER || !job.has("jobs")) return kind;
        return multibranch(job) ? Kind.BUILD : Kind.FOLDER;
    }

    /** Jenkins may set the result while the build still runs. */
    private static Status buildStatus(JsonObject build) {
        return flag(build, "building") ? Status.RUNNING : Status.of(string(build, "result"));
    }

    static Build build(String job, JsonObject build) {
        List<JsonObject> actions = objects(build, "actions");
        String cause = actions.stream().flatMap(it -> objects(it, "causes").stream())
            .map(it -> string(it, "shortDescription")).filter(Objects::nonNull).distinct()
            .map(it -> it.replaceFirst("^Started by (user )?", "")).collect(Collectors.joining(", "));
        Map<String, String> parameters = new LinkedHashMap<>();
        actions.stream().flatMap(it -> objects(it, "parameters").stream()).forEach(it -> parameters.put(text(it, "name"), text(it, "value")));
        return new Build(
            new BuildRef(job, (int) number(build, "number")), text(build, "displayName"), string(build, "description"), buildStatus(build),
            number(build, "timestamp"), number(build, "duration"), number(build, "estimatedDuration"), cause, parameters
        );
    }

    static List<Stage> stages(JsonObject json, String name) {
        return objects(json, name).stream().map(it -> new Stage(
            text(it, "id"), text(it, "name"), string(it, "parameterDescription"), Status.of(string(it, "status")),
            number(it, "startTimeMillis"), number(it, "durationMillis"), number(it, "pauseDurationMillis")
        )).toList();
    }

    static List<Run> runs(String job, JsonArray json) {
        return objects(json).stream().map(it -> new Run(
            new BuildRef(job, (int) number(it, "id")), text(it, "name"), Status.of(string(it, "status")),
            number(it, "startTimeMillis"), number(it, "durationMillis"), stages(it, "stages")
        )).toList();
    }

    static List<Parameter> parameters(JsonObject job) {
        return objects(job, "property").stream().flatMap(it -> objects(it, "parameterDefinitions").stream()).map(it -> {
            JsonObject value = object(it, "defaultParameterValue");
            return parameter(it, value == null ? "" : text(value, "value"), strings(it, "choices"));
        }).toList();
    }

    static List<PendingInput> inputs(JsonArray json) {
        return objects(json).stream().map(input -> {
            String ok = string(input, "proceedText");
            List<Parameter> parameters = objects(input, "inputs").stream().map(it -> {
                JsonObject definition = object(it, "definition");
                return definition == null ? parameter(it, "", List.of()) : parameter(it, text(definition, "defaultVal"), strings(definition, "choices"));
            }).toList();
            return new PendingInput(text(input, "id"), text(input, "message"), ok == null ? "Proceed" : ok, parameters);
        }).toList();
    }

    private static Parameter parameter(JsonObject json, String defaultValue, List<String> choices) {
        Parameter.Type type = switch (text(json, "type")) {
            case "BooleanParameterDefinition" -> Parameter.Type.BOOLEAN;
            case "ChoiceParameterDefinition" -> Parameter.Type.CHOICE;
            case "TextParameterDefinition" -> Parameter.Type.TEXT;
            case "PasswordParameterDefinition" -> Parameter.Type.PASSWORD;
            case "StringParameterDefinition" -> Parameter.Type.STRING;
            default -> choices.isEmpty() ? Parameter.Type.UNSUPPORTED : Parameter.Type.CHOICE;
        };
        String description = StringUtil.removeHtmlTags(text(json, "description"), true).trim();
        // A masked default must not be sent back as if it were the password.
        return new Parameter(text(json, "name"), type, description, type == Parameter.Type.PASSWORD ? "" : defaultValue, choices);
    }

    static List<FailedTest> failedTests(JsonObject json) {
        // Results merged from several reports are wrapped once more.
        Stream<JsonObject> merged = objects(json, "childReports").stream().map(it -> object(it, "result")).filter(Objects::nonNull);
        return Stream.concat(Stream.of(json), merged)
            .flatMap(it -> objects(it, "suites").stream()).flatMap(it -> objects(it, "cases").stream())
            .filter(it -> Set.of("FAILED", "REGRESSION").contains(text(it, "status")))
            .map(it -> {
                String message = Stream.of("errorDetails", "errorStackTrace").map(name -> string(it, name)).filter(Objects::nonNull)
                    .distinct().collect(Collectors.joining("\n\n"));
                return new FailedTest(text(it, "name"), text(it, "className"), message);
            }).toList();
    }

    static BuildDetails details(BuildRef ref, JsonObject json, String page) {
        List<JsonObject> changeSets = new ArrayList<>(objects(json, "changeSets"));
        JsonObject single = object(json, "changeSet");
        if (single != null) changeSets.add(single);
        List<BuildDetails.Change> changes = changeSets.stream().flatMap(it -> objects(it, "items").stream()).map(it -> {
            JsonObject author = object(it, "author");
            return new BuildDetails.Change(text(it, "commitId"), text(it, "msg"), author == null ? "" : text(author, "fullName"));
        }).toList();
        BuildDetails.TestCounts tests = objects(json, "actions").stream().filter(it -> "testReport".equals(string(it, "urlName"))).findFirst()
            .map(it -> new BuildDetails.TestCounts((int) number(it, "failCount"), (int) number(it, "skipCount"), (int) number(it, "totalCount")))
            .orElse(null);

        List<BuildFile> pages = pages(ref, page);
        List<BuildFile> files = new ArrayList<>(pages.stream().filter(it -> it.kind() == BuildFile.Kind.REPORT).toList());
        for (JsonObject artifact : objects(json, "artifacts")) {
            String path = text(artifact, "relativePath");
            files.add(new BuildFile(path, ref.url() + "/artifact/" + Urls.encodePath(path), BuildFile.Kind.ARTIFACT));
        }
        files.addAll(pages.stream().filter(it -> it.kind() == BuildFile.Kind.PAGE).toList());
        return new BuildDetails(changes, tests, files);
    }

    /**
     * The side menu of a build. The JSON API does not list published HTML reports, the page is the only place that does.
     * The publisher writes unusual characters of a report's name as {@code _20}, which tells its pages from those of Jenkins.
     */
    private static List<BuildFile> pages(BuildRef ref, String page) {
        Map<String, BuildFile> found = new LinkedHashMap<>();
        Matcher links = LINK.matcher(page);
        String base = ref.url() + "/";
        while (links.find()) {
            String link = links.group();
            Matcher href = HREF.matcher(link);
            if (!link.contains("task-link") || !href.find()) continue;
            String path = href.group(1).replaceAll("/+$", "");
            int at = path.indexOf(base);
            String segment = at < 0 ? "" : path.substring(at + base.length());
            if (segment.isEmpty() || segment.contains("/") || COVERED.contains(segment)) continue;
            Matcher label = LINK_TEXT.matcher(link);
            String text = label.find() ? StringUtil.unescapeXmlEntities(StringUtil.removeHtmlTags(label.group(1))).trim() : "";
            boolean report = ESCAPED.matcher(segment).find() || segment.toLowerCase().contains("report");
            found.putIfAbsent(segment, new BuildFile(
                text.isEmpty() ? segment : text, base + segment, report ? BuildFile.Kind.REPORT : BuildFile.Kind.PAGE
            ));
        }
        return List.copyOf(found.values());
    }

    /** Null when the value is missing. */
    static String string(JsonObject json, String name) {
        JsonElement value = json.get(name);
        if (value == null || value.isJsonNull()) return null;
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }

    static String text(JsonObject json, String name) {
        return Objects.requireNonNullElse(string(json, name), "");
    }

    static JsonObject object(JsonObject json, String name) {
        return json.get(name) instanceof JsonObject value ? value : null;
    }

    static List<JsonObject> objects(JsonObject json, String name) {
        return json.get(name) instanceof JsonArray values ? objects(values) : List.of();
    }

    /** Jenkins leaves {@code {}} or null in place of things that are not exported. */
    private static List<JsonObject> objects(JsonArray values) {
        return values.asList().stream().filter(JsonObject.class::isInstance).map(JsonObject.class::cast).toList();
    }

    private static List<String> strings(JsonObject json, String name) {
        return json.get(name) instanceof JsonArray values ? values.asList().stream().map(JsonElement::getAsString).toList() : List.of();
    }

    static long number(JsonObject json, String name) {
        JsonElement value = json.get(name);
        return value == null || value.isJsonNull() ? 0 : value.getAsLong();
    }

    static boolean flag(JsonObject json, String name) {
        return "true".equals(string(json, name));
    }
}
