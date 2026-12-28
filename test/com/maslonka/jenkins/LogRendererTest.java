package com.maslonka.jenkins;

import com.intellij.testFramework.ApplicationRule;
import org.junit.ClassRule;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class LogRendererTest {
    @ClassRule
    public static final ApplicationRule APPLICATION = new ApplicationRule();

    @Test
    public void cleansTheLogAndHoldsBackALineThatIsNotComplete() {
        LogRenderer renderer = new LogRenderer();
        LogRenderer.Chunk first = renderer.add("\u001b[8mha:////abc==\u001b[0m[Pipeline] sh\r\n 10%\r100%\n\u001b[31mred\u001b[0m [ERR", false);
        assertEquals("[Pipeline] sh\n100%\n", first.text());
        LogRenderer.Chunk second = renderer.add("OR]\nERROR: script returned exit code 1", true);
        assertEquals("red [ERROR]\nERROR: script returned exit code 1\n", second.text());
        assertEquals(List.of("red [ERROR]\n".length()), second.errors());
        assertEquals("", renderer.add("", true).text());
    }

    @Test
    public void findsWhereStepsStart() {
        LogRenderer.Chunk chunk = new LogRenderer().add(LogRenderer.STEP_MARK + "Echo\n▶ printed by the job\n" + LogRenderer.STEP_MARK + "Shell\n", true);
        assertEquals("▶ Echo\n▶ printed by the job\n▶ Shell\n", chunk.text());
        assertEquals(List.of(0, "▶ Echo\n▶ printed by the job\n".length()), chunk.steps());
    }
}
