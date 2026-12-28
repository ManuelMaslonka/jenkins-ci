package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.JBColor;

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
            case SUCCESS -> new JBColor(0x5FB865, 0x57965C);
            case UNSTABLE, WAITING -> new JBColor(0xE8A33D, 0xC29E4A);
            case FAILED -> new JBColor(0xE55765, 0xDB5C5C);
            case RUNNING -> new JBColor(0x4682FA, 0x548AF7);
            case ABORTED, SKIPPED -> new JBColor(0xA8ADBD, 0x6F737A);
        };
    }

    Icon icon() {
        return switch (this) {
            case RUNNING -> AnimatedIcon.Default.INSTANCE;
            case WAITING -> AllIcons.Actions.Pause;
            case SUCCESS -> AllIcons.RunConfigurations.TestPassed;
            case UNSTABLE -> AllIcons.RunConfigurations.TestFailed;
            case FAILED -> AllIcons.RunConfigurations.TestError;
            case ABORTED -> AllIcons.RunConfigurations.TestTerminated;
            case SKIPPED -> AllIcons.RunConfigurations.TestIgnored;
        };
    }
}
