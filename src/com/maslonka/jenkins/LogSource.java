package com.maslonka.jenkins;

import java.util.List;

/** Reads a log piece by piece, in the background. */
interface LogSource {
    /** {@code steps} are all steps known so far, in the order of the log. Empty when the log is not divided into steps. */
    record Piece(String text, boolean done, List<Stage> steps) {}

    Piece next() throws JenkinsException;
}
