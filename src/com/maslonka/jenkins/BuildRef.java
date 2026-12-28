package com.maslonka.jenkins;

record BuildRef(String job, int number) {
    /** The path of the build on the server. */
    String url() {
        return Urls.job(job) + "/" + number;
    }

    @Override
    public String toString() {
        return Urls.label(job) + " #" + number;
    }
}
