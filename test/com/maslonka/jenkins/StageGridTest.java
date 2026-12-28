package com.maslonka.jenkins;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class StageGridTest {
    private static Stage stage(String name, Status status, long duration, long paused) {
        return new Stage(name, name, null, status, 0, duration, paused);
    }

    private static Run run(int number, Status status, long duration, Stage... stages) {
        return new Run(new BuildRef("app", number), "#" + number, status, 0, duration, List.of(stages));
    }

    private static List<String> names(StageGrid grid) {
        return grid.columns.stream().map(it -> it.key().name()).toList();
    }

    @Test
    public void averagesOnlyWhatWentWellAndWithoutWaitingForInput() {
        StageGrid grid = new StageGrid(List.of(
            run(3, Status.FAILED, 50, stage("Checkout", Status.SUCCESS, 100, 0), stage("Approve", Status.SUCCESS, 5_100, 5_000), stage("Deploy", Status.FAILED, 7, 0)),
            run(2, Status.SUCCESS, 9_000, stage("Checkout", Status.SUCCESS, 300, 0), stage("Approve", Status.SKIPPED, 40, 0), stage("Deploy", Status.SUCCESS, 700, 0))
        ));
        assertEquals(List.of(200L, 100L, 700L), grid.columns.stream().map(StageGrid.Column::average).toList());
        assertEquals(9_000, grid.average);
        assertArrayEquals(new double[]{0.2, 0.3}, grid.share(1), 0.0001);
    }

    @Test
    public void joinsBuildsWithDifferentStages() {
        StageGrid grid = new StageGrid(List.of(
            run(4, Status.ABORTED, 5),
            run(3, Status.FAILED, 5, stage("Checkout", Status.SUCCESS, 1, 0), stage("Build", Status.FAILED, 1, 0)),
            run(2, Status.SUCCESS, 5, stage("Checkout", Status.SUCCESS, 1, 0), stage("Lint", Status.SUCCESS, 1, 0), stage("Build", Status.SUCCESS, 1, 0), stage("Deploy", Status.SUCCESS, 1, 0))
        ));
        assertEquals(List.of("Checkout", "Lint", "Build", "Deploy"), names(grid));
        assertEquals("a build without stages has no row", 2, grid.runs.size());
        assertNull(grid.at(0, 1));
        assertEquals(Status.FAILED, grid.at(0, 2).status());
        assertEquals(1, grid.row(new BuildRef("app", 2)));
        assertEquals(-1, grid.row(null));
    }

    @Test
    public void keepsParallelStagesOfTheSameNameApart() {
        StageGrid grid = new StageGrid(List.of(run(1, Status.SUCCESS, 5, stage("Test", Status.SUCCESS, 1, 0), stage("Test", Status.FAILED, 2, 0))));
        assertEquals(Arrays.asList("Test", "Test"), names(grid));
        assertEquals(Status.FAILED, grid.at(0, 1).status());
    }
}
