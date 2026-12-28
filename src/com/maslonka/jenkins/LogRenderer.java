package com.maslonka.jenkins;

import com.intellij.execution.process.AnsiEscapeDecoder;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.ui.ConsoleViewContentType;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Turns the parts of a raw log into text for the editor. A line that is not complete yet waits for the next part. */
final class LogRenderer {
    /** Opens the log of a step inside the log of a stage. The first character is not shown, it only tells the line from the output of a job. */
    static final String STEP_MARK = "\uE000▶ ";

    /** Data for the web page that Jenkins hides in the log between two escape sequences. */
    private static final Pattern NOTE = Pattern.compile("\u001b\\[8mha:.*?\u001b\\[0m");
    private static final Pattern ERASE = Pattern.compile("\u001b\\[[0-9;]*[KJ]");
    private static final Pattern COLOR = Pattern.compile("\u001b\\[[0-9;]*m");
    private static final Pattern ERROR = Pattern.compile(
        "^\\[ERROR]|BUILD FAILURE|COMPILATION ERROR|npm ERR!|npm error|error TS\\d+|^ERROR: |^Caused by: "
            + "|script returned exit code [1-9]|^Finished: FAILURE");

    record Span(int start, int end, ConsoleViewContentType type) {}

    /** Positions count from the start of {@code text}; {@code errors} and {@code steps} are the starts of such lines. */
    record Chunk(String text, List<Span> spans, List<Integer> errors, List<Integer> steps) {}

    private final AnsiEscapeDecoder decoder = new AnsiEscapeDecoder();
    private String rest = "";

    Chunk add(String part, boolean last) {
        String raw = rest + part;
        int complete = last ? raw.length() : raw.lastIndexOf('\n') + 1;
        rest = raw.substring(complete);
        StringBuilder text = new StringBuilder();
        List<Span> spans = new ArrayList<>();
        List<Integer> errors = new ArrayList<>();
        List<Integer> steps = new ArrayList<>();
        if (complete == 0) return new Chunk("", spans, errors, steps);

        String lines = raw.substring(0, raw.charAt(complete - 1) == '\n' ? complete - 1 : complete);
        for (String line : lines.split("\n", -1)) {
            String shown = lastState(ERASE.matcher(NOTE.matcher(line).replaceAll("")).replaceAll(""));
            int start = text.length();
            if (shown.startsWith(STEP_MARK)) {
                steps.add(start);
                text.append(shown.substring(1)).append('\n');
                spans.add(new Span(start, text.length() - 1, ConsoleViewContentType.USER_INPUT));
                continue;
            }
            decoder.escapeText(shown, ProcessOutputTypes.STDOUT, (chunk, key) -> {
                int from = text.length();
                text.append(chunk);
                ConsoleViewContentType type = ConsoleViewContentType.getConsoleViewType(key);
                if (type != ConsoleViewContentType.NORMAL_OUTPUT) spans.add(new Span(from, text.length(), type));
            });
            ConsoleViewContentType type = lineType(COLOR.matcher(shown).replaceAll(""));
            if (type != null && text.length() > start) spans.add(new Span(start, text.length(), type));
            if (type == ConsoleViewContentType.ERROR_OUTPUT) errors.add(start);
            text.append('\n');
        }
        return new Chunk(text.toString(), spans, errors, steps);
    }

    /** A progress bar rewrites its line, only the last state matters. */
    private static String lastState(String line) {
        String text = line.replaceAll("\r+$", "");
        return text.substring(text.lastIndexOf('\r') + 1);
    }

    private static ConsoleViewContentType lineType(String line) {
        if (line.startsWith("[Pipeline]")) return ConsoleViewContentType.LOG_DEBUG_OUTPUT;
        return ERROR.matcher(line).find() ? ConsoleViewContentType.ERROR_OUTPUT : null;
    }
}
