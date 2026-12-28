package com.maslonka.jenkins;

import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class ParameterDialogTest extends BasePlatformTestCase {
    public void testSendsTheValuesOfAnOlderBuildAndStaysOpenWhenJenkinsRefuses() {
        List<Parameter> parameters = List.of(
            new Parameter("branch", Parameter.Type.STRING, "Which branch", "develop", List.of()),
            new Parameter("dev", Parameter.Type.BOOLEAN, "", "false", List.of()),
            new Parameter("env", Parameter.Type.CHOICE, "", "a", List.of("a", "b")),
            new Parameter("pin", Parameter.Type.PASSWORD, "", "", List.of())
        );
        AtomicBoolean refuse = new AtomicBoolean(true);
        List<Map<String, String>> sent = Collections.synchronizedList(new ArrayList<>());
        List<Integer> accepted = new ArrayList<>();
        ParameterDialog<Integer> dialog = new ParameterDialog<>(
            getProject(), "Build", "Build", null, parameters, Map.of("branch", "master", "dev", "true", "env", "gone"), values -> {
                sent.add(values);
                if (refuse.get()) throw new JenkinsException("no", 403);
                return 42;
            }, accepted::add);
        try {
            dialog.performOKAction();
            PlatformTestUtil.waitWithEventsDispatching("refused", () -> sent.size() == 1 && dialog.isOKActionEnabled(), 10);
            assertFalse(dialog.isOK());
            refuse.set(false);
            dialog.performOKAction();
            PlatformTestUtil.waitWithEventsDispatching("closed", dialog::isOK, 10);
            // The password was left empty, so Jenkins keeps its default. A choice that is gone falls back to the first one.
            assertEquals(Map.of("branch", "master", "dev", "true", "env", "a"), sent.getLast());
            assertEquals(List.of(42), accepted);
        } finally {
            Disposer.dispose(dialog.getDisposable());
        }
    }
}
