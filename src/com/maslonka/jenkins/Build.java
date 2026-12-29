package com.maslonka.jenkins;

import java.util.Map;
import java.util.regex.Pattern;

/** Times are in milliseconds; {@code description} may be null. */
record Build(
    BuildRef ref, String name, String description, Status status, long started, long duration, long estimated,
    String cause, Map<String, String> parameters
) {
    private static final Pattern BRANCH = Pattern.compile("(git_?)?branch(_?name)?", Pattern.CASE_INSENSITIVE);

    /** Jenkins does not know a branch, but a job that builds more of them usually has a parameter for it. Empty when there is none. */
    String branch() {
        return parameters.entrySet().stream().filter(it -> BRANCH.matcher(it.getKey()).matches()).map(Map.Entry::getValue).findFirst().orElse("");
    }

    /** How long it took, or how long it has been running. */
    long time(long now) {
        return status.active() ? now - started : duration;
    }
}
