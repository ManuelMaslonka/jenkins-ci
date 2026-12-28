package com.maslonka.jenkins;

import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** The logs of all steps of a stage, one after another: Jenkins has no log for the stage itself. */
final class StageLog implements LogSource {
    /** A stage often has dozens of short steps, one request after another would take too long. */
    private static final int AT_ONCE = 8;

    private final JenkinsClient client;
    private final BuildRef ref;
    private final String stage;
    private int finished;
    /** The log of a step that still runs. */
    private BuildLog current;

    StageLog(JenkinsClient client, BuildRef ref, String stage) {
        this.client = client;
        this.ref = ref;
        this.stage = stage;
    }

    @Override
    public Piece next() throws JenkinsException {
        // Read before the logs, so that the last round gets all of them.
        JenkinsClient.Stages state = client.steps(ref, stage);
        List<Stage> steps = state.list();
        StringBuilder text = new StringBuilder();
        while (finished < steps.size()) {
            List<Stage> batch = steps.stream().skip(finished).takeWhile(it -> !it.status().active()).limit(AT_ONCE).toList();
            if (current == null && !batch.isEmpty()) {
                List<String> logs = complete(batch);
                for (int i = 0; i < batch.size(); i++) {
                    addLine(text, LogRenderer.STEP_MARK + batch.get(i).title());
                    addLine(text, logs.get(i));
                }
                finished += batch.size();
                continue;
            }
            if (current == null) {
                current = new BuildLog(client, ref, steps.get(finished).id());
                addLine(text, LogRenderer.STEP_MARK + steps.get(finished).title());
            }
            Piece piece = read(current);
            if (!piece.done()) return new Piece(text.append(piece.text()).toString(), false, steps);
            addLine(text, piece.text());
            finished++;
            current = null;
        }
        return new Piece(text.toString(), !state.status().active(), steps);
    }

    private List<String> complete(List<Stage> steps) throws JenkinsException {
        List<Future<String>> logs = steps.stream()
            .map(step -> AppExecutorUtil.getAppExecutorService().submit(() -> read(new BuildLog(client, ref, step.id())).text())).toList();
        String[] texts = new String[logs.size()];
        try {
            for (int i = 0; i < texts.length; i++) texts[i] = logs.get(i).get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof JenkinsException failure) throw failure;
            throw new JenkinsException("The log cannot be read.", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JenkinsException("The request was interrupted.", e);
        }
        return List.of(texts);
    }

    private static Piece read(BuildLog log) throws JenkinsException {
        try {
            return log.next();
        } catch (JenkinsException e) {
            // A step that printed nothing has no log.
            if (e.status == 404) return new Piece("", true, List.of());
            throw e;
        }
    }

    private static void addLine(StringBuilder text, String piece) {
        text.append(piece);
        if (!piece.isEmpty() && !piece.endsWith("\n")) text.append('\n');
    }
}
