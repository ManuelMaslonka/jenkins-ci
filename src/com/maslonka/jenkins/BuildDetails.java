package com.maslonka.jenkins;

import java.util.List;

/** {@code tests} is null when the build has no test results. */
record BuildDetails(List<Change> changes, TestCounts tests, List<BuildFile> files) {
    record Change(String commit, String message, String author) {}

    record TestCounts(int failed, int skipped, int total) {}
}
