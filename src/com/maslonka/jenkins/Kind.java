package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;

import javax.swing.Icon;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What a job is for, in the order of the list. Jenkins does not know it, so it is read from the name. */
enum Kind {
    FOLDER("Folders"),
    BRANCH("Branches"),
    BUILD("Build", "build", "builds", "compile", "package", "ci"),
    DEPLOY("Deploy", "deploy", "deployment", "undeploy", "rollout", "rollback"),
    RELEASE("Release", "release", "releases", "publish"),
    TEST("Tests", "test", "tests", "testing", "qa", "e2e", "playwright", "smoke", "perf"),
    OTHER("Other");

    final String text;
    private final Set<String> words;

    Kind(String text, String... words) {
        this.text = text;
        this.words = Set.of(words);
    }

    /** The first of these that a word of the name belongs to, so "qa_deploy" deploys and "api_test_build" tests. */
    static Kind of(String name) {
        List<String> parts = List.of(name.replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(Locale.ROOT).split("[^a-z0-9]+"));
        for (Kind kind : List.of(RELEASE, DEPLOY, TEST, BUILD)) {
            if (parts.stream().anyMatch(kind.words::contains)) return kind;
        }
        return OTHER;
    }

    Icon icon() {
        return switch (this) {
            case FOLDER -> AllIcons.Nodes.Folder;
            case BRANCH -> AllIcons.Vcs.Branch;
            default -> Look.icon("job-" + name().toLowerCase(Locale.ROOT));
        };
    }
}
