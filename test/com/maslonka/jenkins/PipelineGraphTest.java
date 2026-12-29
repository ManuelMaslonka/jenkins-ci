package com.maslonka.jenkins;

import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class PipelineGraphTest {
    private static PipelineGraph.Node node(String id, String... after) {
        return new PipelineGraph.Node(id, id, Status.SUCCESS, "", Set.of(after));
    }

    private static PipelineGraph.Layout layout(PipelineGraph.Node... nodes) {
        return PipelineGraph.Layout.of(List.of(nodes));
    }

    @Test
    public void putsWhatRanTogetherInOneColumn() {
        PipelineGraph.Layout found = layout(node("prepare"), node("verify", "prepare"), node("images", "prepare"),
            node("release", "prepare", "verify", "images"), node("deploy", "release", "prepare"));
        assertEquals(List.of(List.of(0), List.of(1, 2), List.of(3), List.of(4)), found.columns());
        assertEquals("no line that the others already say", List.of(Set.of(), Set.of(0), Set.of(0), Set.of(1, 2), Set.of(3)), found.after());
    }

    @Test
    public void aLineThatPassesAColumnGetsItsOwnPlace() {
        PipelineGraph.Layout found = layout(node("lint"), node("build"), node("test", "build"), node("deploy", "lint", "test"));
        assertEquals(List.of(List.of(0, 1), List.of(2, -1), List.of(3)), found.columns());
    }

    @Test
    public void survivesWhatCannotBeDrawn() {
        assertEquals(List.of(), layout().columns());
        assertEquals("an unknown one is left out", List.of(Set.of()), layout(node("a", "gone")).after());
        layout(node("a", "b"), node("b", "a"), node("c", "c"));
    }

    private static Stage stage(String id, int from, int seconds, Status status) {
        return new Stage(id, id, null, status, from * 1000L, seconds * 1000L, 0);
    }

    @Test
    public void stagesThatRanAtTheSameTimeAreParallel() {
        List<PipelineGraph.Node> nodes = BuildPanel.graph(List.of(stage("prepare", 0, 5, Status.SUCCESS), stage("verify", 5, 200, Status.SUCCESS),
            stage("images", 5, 100, Status.SUCCESS), stage("release", 205, 0, Status.RUNNING), stage("deploy", 205, 0, Status.SKIPPED)), 300_000);
        assertEquals(List.of(List.of(0), List.of(1, 2), List.of(3, 4)), PipelineGraph.Layout.of(nodes).columns());
        assertEquals("a running one is measured until now", "1m 35s", nodes.get(3).time());
    }
}
