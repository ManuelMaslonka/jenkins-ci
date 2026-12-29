package com.maslonka.jenkins;

import com.intellij.openapi.util.IconLoader;

import javax.swing.Icon;
import java.awt.Color;
import java.util.List;

/** The names are the words of the core API ({@code FAILURE}) and of the pipeline API ({@code FAILED}). */
enum Status {
    RUNNING("Running", "IN_PROGRESS"),
    WAITING("Waiting for input", "PAUSED_PENDING_INPUT"),
    SUCCESS("Success", "SUCCESS"),
    UNSTABLE("Unstable", "UNSTABLE"),
    FAILED("Failed", "FAILURE", "FAILED"),
    ABORTED("Aborted", "ABORTED"),
    SKIPPED("Not run", "NOT_BUILT", "NOT_EXECUTED");

    final String text;
    private final List<String> names;

    Status(String text, String... names) {
        this.text = text;
        this.names = List.of(names);
    }

    static Status of(String name) {
        for (Status status : values()) {
            if (name != null && status.names.contains(name)) return status;
        }
        return SKIPPED;
    }

    boolean active() {
        return this == RUNNING || this == WAITING;
    }

    Color color() {
        return switch (this) {
            case SUCCESS -> Look.GREEN;
            case UNSTABLE, WAITING -> Look.AMBER;
            case FAILED -> Look.RED;
            case RUNNING -> Look.ACCENT;
            case ABORTED, SKIPPED -> Look.GRAY;
        };
    }

    Icon icon() {
        return switch (this) {
            case RUNNING -> Look.RUNNING;
            case WAITING -> icon("waiting");
            case SUCCESS -> icon("success");
            case UNSTABLE -> icon("unstable");
            case FAILED -> icon("failed");
            case ABORTED -> icon("aborted");
            case SKIPPED -> icon("skipped");
        };
    }

    /** The same pictures as in Pipeline Desk for GitHub. */
    static Icon icon(String name) {
        return IconLoader.getIcon("/icons/status/" + name + ".svg", Status.class);
    }
}
