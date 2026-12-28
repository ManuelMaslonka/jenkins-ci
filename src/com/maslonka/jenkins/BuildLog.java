package com.maslonka.jenkins;

import java.util.List;

/** The log of one step, or of the whole build when {@code step} is null. */
final class BuildLog implements LogSource {
    private final JenkinsClient client;
    private final BuildRef ref;
    private final String step;
    private long position;

    BuildLog(JenkinsClient client, BuildRef ref, String step) {
        this.client = client;
        this.ref = ref;
        this.step = step;
    }

    @Override
    public Piece next() throws JenkinsException {
        JenkinsClient.LogPart part = client.log(ref, step, position);
        position = part.next();
        return new Piece(part.text(), !part.more(), List.of());
    }
}
