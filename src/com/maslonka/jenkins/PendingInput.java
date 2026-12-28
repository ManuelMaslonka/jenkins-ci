package com.maslonka.jenkins;

import java.util.List;

/** A question a pipeline waits for; {@code ok} is the text of the button that lets it go on. */
record PendingInput(String id, String message, String ok, List<Parameter> parameters) {
    boolean supported() {
        return parameters.stream().noneMatch(it -> it.type() == Parameter.Type.UNSUPPORTED);
    }
}
