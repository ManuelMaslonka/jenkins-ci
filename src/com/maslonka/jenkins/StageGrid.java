package com.maslonka.jenkins;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToLongFunction;

/** Builds as rows and stages as columns. Builds of one job can have different stages, a column exists for each that any of them has. */
final class StageGrid {
    /** Parallel branches may repeat the name of a stage, {@code repeat} tells them apart. */
    record Key(String name, int repeat) {}

    /** Averages count only what went well, because a failed stage usually ends early. They are 0 when nothing did. */
    record Column(Key key, long average) {}

    final List<Run> runs;
    final List<Column> columns;
    /** The average time of a whole build. */
    final long average;
    private final List<Map<Key, Stage>> cells;

    StageGrid(List<Run> runs) {
        this.runs = runs.stream().filter(it -> !it.stages().isEmpty()).toList();
        cells = this.runs.stream().map(it -> byKey(it.stages())).toList();
        average = average(this.runs.stream().filter(it -> good(it.status())).toList(), Run::duration);
        columns = keys().stream().map(key -> {
            List<Stage> stages = cells.stream().map(it -> it.get(key)).filter(it -> it != null && good(it.status())).toList();
            return new Column(key, average(stages, it -> it.working(0)));
        }).toList();
    }

    /** Null when the build does not have the stage, for example because it failed before. */
    Stage at(int row, int column) {
        return cells.get(row).get(columns.get(column).key());
    }

    int row(BuildRef ref) {
        for (int i = 0; i < runs.size(); i++) if (runs.get(i).ref().equals(ref)) return i;
        return -1;
    }

    /** Where the average of the column starts and ends when all averages are put one after another, from 0 to 1. */
    double[] share(int column) {
        double before = columns.stream().limit(column).mapToLong(Column::average).sum();
        double all = Math.max(1, columns.stream().mapToLong(Column::average).sum());
        return new double[]{before / all, (before + columns.get(column).average()) / all};
    }

    /** The order of the newest build; a stage only an older one has goes after the one it followed there. */
    private List<Key> keys() {
        List<Key> keys = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            int next = 0;
            for (Key key : keysOf(runs.get(i).stages())) {
                int found = keys.indexOf(key);
                if (found < 0) keys.add(next++, key);
                else next = found + 1;
            }
        }
        return keys;
    }

    private static List<Key> keysOf(List<Stage> stages) {
        Map<String, Integer> seen = new HashMap<>();
        return stages.stream().map(it -> new Key(it.name(), seen.merge(it.name(), 1, Integer::sum))).toList();
    }

    private static Map<Key, Stage> byKey(List<Stage> stages) {
        List<Key> keys = keysOf(stages);
        Map<Key, Stage> found = new HashMap<>();
        for (int i = 0; i < keys.size(); i++) found.put(keys.get(i), stages.get(i));
        return found;
    }

    private static boolean good(Status status) {
        return status == Status.SUCCESS || status == Status.UNSTABLE;
    }

    private static <T> long average(List<T> values, ToLongFunction<T> time) {
        return Math.round(values.stream().filter(Objects::nonNull).mapToLong(time).average().orElse(0));
    }
}
