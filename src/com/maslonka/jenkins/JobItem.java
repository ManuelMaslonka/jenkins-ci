package com.maslonka.jenkins;

import java.util.List;

/**
 * A job, or a folder or multibranch project when {@code children} is not null.
 * {@code path} is the full name with encoded branches; {@code last} is null when the job was never built.
 */
record JobItem(String path, String name, Kind kind, List<JobItem> children, LastBuild last) {
    record LastBuild(int number, Status status, long started) {}

    /** Keeps the tree expanded over a refresh, which compares nodes by their text. */
    @Override
    public String toString() {
        return path;
    }
}
