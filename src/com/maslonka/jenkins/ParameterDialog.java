package com.maslonka.jenkins;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.ComboboxSpeedSearch;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.JComponent;
import java.awt.Dimension;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The form of a job or of a pipeline that waits for input. */
final class ParameterDialog<T> extends DialogWrapper {
    /** Sends the values to Jenkins, in the background. */
    interface Submit<T> {
        T send(Map<String, String> values) throws JenkinsException;
    }

    private record Field(Parameter parameter, JComponent component, Supplier<String> value) {}

    private final Project project;
    private final String message;
    private final List<Field> fields;
    private final Submit<T> submit;
    private final Consumer<T> accepted;
    private Loader sending;

    /** {@code message} may be null, {@code previous} fills the form in from an older build. */
    ParameterDialog(
        Project project, String title, String ok, String message, List<Parameter> parameters, Map<String, String> previous,
        Submit<T> submit, Consumer<T> accepted
    ) {
        super(project);
        this.project = project;
        this.message = message;
        this.submit = submit;
        this.accepted = accepted;
        fields = parameters.stream().map(it -> field(it, previous.getOrDefault(it.name(), it.defaultValue()))).toList();
        setTitle(title);
        setOKButtonText(ok);
        init();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return fields.isEmpty() ? null : fields.getFirst().component();
    }

    @Override
    protected JComponent createCenterPanel() {
        FormBuilder form = FormBuilder.createFormBuilder();
        if (message != null) form.addComponent(new JBLabel(Ui.html(message)));
        if (fields.isEmpty()) form.addComponent(new JBLabel("There are no parameters to fill in."));
        for (Field field : fields) {
            JComponent component = field.component();
            String name = field.parameter().name();
            if (component instanceof JBCheckBox) form.addComponentToRightColumn(component);
            else form.addLabeledComponent(name + ":", component instanceof JBTextArea ? new JBScrollPane(component) : component);
            String description = field.parameter().description();
            if (!description.isEmpty() && !description.equals(name)) {
                form.addComponentToRightColumn(new JBLabel(Ui.html(description), UIUtil.ComponentStyle.SMALL, UIUtil.FontColor.BRIGHTER), 1);
            }
        }
        JComponent content = new BorderLayoutPanel().addToTop(form.getPanel());
        JBScrollPane scroll = new JBScrollPane(content);
        scroll.setBorder(JBUI.Borders.empty());
        Dimension size = content.getPreferredSize();
        scroll.setPreferredSize(new Dimension(
            Math.clamp(size.width + JBUI.scale(16), JBUI.scale(420), JBUI.scale(720)), Math.min(size.height + JBUI.scale(8), JBUI.scale(560))));
        return scroll;
    }

    private static Field field(Parameter parameter, String value) {
        return switch (parameter.type()) {
            case BOOLEAN -> {
                JBCheckBox box = new JBCheckBox(parameter.name(), Boolean.parseBoolean(value));
                yield new Field(parameter, box, () -> String.valueOf(box.isSelected()));
            }
            case CHOICE -> {
                ComboBox<String> box = new ComboBox<>(parameter.choices().toArray(String[]::new));
                if (parameter.choices().contains(value)) box.setSelectedItem(value);
                // The branches of a repository are a long list.
                box.setSwingPopup(false);
                ComboboxSpeedSearch.installOn(box);
                yield new Field(parameter, box, () -> box.getSelectedItem() instanceof String selected ? selected : "");
            }
            case PASSWORD -> {
                JBPasswordField password = new JBPasswordField();
                yield new Field(parameter, password, () -> new String(password.getPassword()));
            }
            case TEXT -> {
                JBTextArea area = new JBTextArea(value, 4, 40);
                yield new Field(parameter, area, area::getText);
            }
            default -> {
                JBTextField text = new JBTextField(value);
                yield new Field(parameter, text, text::getText);
            }
        };
    }

    /** Closes only after Jenkins accepted the values, so a refused form keeps everything that was filled in. */
    @Override
    protected void doOKAction() {
        Map<String, String> values = new LinkedHashMap<>();
        for (Field field : fields) {
            String value = field.value().get();
            // Without a password Jenkins uses the default one, which it does not tell.
            if (field.parameter().type() != Parameter.Type.PASSWORD || !value.isEmpty()) values.put(field.parameter().name(), value);
        }
        setOKActionEnabled(false);
        setErrorText(null);
        sending = new Loader(project, ModalityState.current());
        sending.load(() -> submit.send(values), result -> {
            close(OK_EXIT_CODE);
            accepted.accept(result);
        }, e -> {
            setErrorText(e.getMessage());
            setOKActionEnabled(true);
        });
    }

    /** The request may already be on its way, so the dialog waits for its answer. */
    @Override
    public void doCancelAction() {
        if (sending == null || !sending.active()) super.doCancelAction();
    }
}
