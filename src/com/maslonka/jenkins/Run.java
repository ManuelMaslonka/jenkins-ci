package com.maslonka.jenkins;

import java.util.List;

/** A build of a pipeline together with its stages. */
record Run(BuildRef ref, String name, Status status, long started, long duration, List<Stage> stages) {}
