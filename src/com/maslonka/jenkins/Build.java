package com.maslonka.jenkins;

import java.util.Map;

/** Times are in milliseconds; {@code description} may be null. */
record Build(
    BuildRef ref, String name, String description, Status status, long started, long duration, long estimated,
    String cause, Map<String, String> parameters
) {}
