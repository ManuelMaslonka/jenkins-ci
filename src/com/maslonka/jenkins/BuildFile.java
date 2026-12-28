package com.maslonka.jenkins;

/** An archived file, or a page from the side menu of a build such as a published HTML report. */
record BuildFile(String name, String path, Kind kind) {
    enum Kind { REPORT, ARTIFACT, PAGE }

    /** Published reports are directories, which Jenkins zips on request. */
    String downloadPath() {
        return kind == Kind.REPORT ? path + "/*zip*/" + last(path) + ".zip" : path;
    }

    String downloadName() {
        return Urls.decode(last(downloadPath()));
    }

    private static String last(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
