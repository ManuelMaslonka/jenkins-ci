package com.maslonka.jenkins;

/** The message is shown to the user. */
final class JenkinsException extends Exception {
    /** The HTTP status when Jenkins refused the request, 0 when there was no answer to use. */
    final int status;

    JenkinsException(String message, int status) {
        super(message);
        this.status = status;
    }

    JenkinsException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }
}
