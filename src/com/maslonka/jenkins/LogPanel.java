package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.command.undo.UndoUtil;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.editor.EditorSettings;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.actions.ScrollToTheEndToolbarAction;
import com.intellij.openapi.editor.actions.ToggleUseSoftWrapsToolbarAction;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.impl.softwrap.SoftWrapAppliancePlaces;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBPanelWithEmptyText;
import com.intellij.util.DocumentUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Shows a log and follows it until it is complete. It is an editor, because a console drops the start of a long log. */
final class LogPanel extends SimpleToolWindowPanel implements Disposable {
    private record Round(LogRenderer.Chunk chunk, boolean done, List<Stage> steps) {}

    private final Supplier<LogSource> source;
    private final Loader loader;
    private final EditorEx editor;
    /** Where lines that look like an error start. */
    private final List<Integer> errors = new ArrayList<>();
    /** Where the log of each step starts, in the order of the list. */
    private final List<Integer> stepStarts = new ArrayList<>();
    private final CollectionListModel<Stage> stepModel = new CollectionListModel<>();
    private final JBList<Stage> steps = new JBList<>(stepModel);
    /** The steps next to the log. */
    private final OnePixelSplitter divided = new OnePixelSplitter(false, "JenkinsCi.steps", 0.3f);

    LogPanel(Project project, Supplier<LogSource> source, Runnable openPage) {
        super(false, true);
        this.source = source;
        loader = new Loader(project);
        EditorFactory factory = EditorFactory.getInstance();
        editor = (EditorEx) factory.createViewer(factory.createDocument(""), project, EditorKind.CONSOLE);
        UndoUtil.disableUndoFor(editor.getDocument());
        EditorSettings settings = editor.getSettings();
        settings.setLineNumbersShown(true);
        settings.setFoldingOutlineShown(false);
        settings.setLineMarkerAreaShown(false);
        settings.setRightMarginShown(false);
        settings.setCaretRowShown(true);
        settings.setAdditionalLinesCount(0);
        editor.setBorder(JBUI.Borders.empty());
        setToolbar(Ui.toolbar(this, false, new DefaultActionGroup(
            Ui.action("Refresh", AllIcons.Actions.Refresh, () -> true, this::load),
            Ui.action("Previous Error", AllIcons.Actions.PreviousOccurence, () -> !errors.isEmpty(), () -> showError(false)),
            Ui.action("Next Error", AllIcons.Actions.NextOccurence, () -> !errors.isEmpty(), () -> showError(true)),
            new ToggleUseSoftWrapsToolbarAction(SoftWrapAppliancePlaces.CONSOLE) {
                @Override
                protected Editor getEditor(@NotNull AnActionEvent e) {
                    return editor;
                }
            },
            new ScrollToTheEndToolbarAction(editor),
            Ui.action("Open Jenkins Page", AllIcons.General.Web, () -> true, openPage)
        )));
        steps.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        steps.getAccessibleContext().setAccessibleName("Steps");
        steps.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        steps.setCellRenderer(new StepRenderer());
        steps.addListSelectionListener(e -> {
            int step = steps.getSelectedIndex();
            if (!e.getValueIsAdjusting() && step >= 0 && step < stepStarts.size()) showStep(stepStarts.get(step));
        });
        divided.setFirstComponent(ScrollPaneFactory.createScrollPane(steps, true));
        load();
    }

    private void load() {
        message("Loading the log…");
        errors.clear();
        stepStarts.clear();
        stepModel.removeAll();
        DocumentUtil.writeInRunUndoTransparentAction(() -> editor.getDocument().setText(""));
        editor.getMarkupModel().removeAllHighlighters();
        next(source.get(), new LogRenderer(), true);
    }

    private void next(LogSource log, LogRenderer renderer, boolean first) {
        loader.load(() -> {
            LogSource.Piece piece = log.next();
            return new Round(renderer.add(piece.text(), piece.done()), piece.done(), piece.steps());
        }, round -> {
            append(round.chunk());
            showSteps(round.steps());
            if (editor.getDocument().getTextLength() > 0) showLog();
            else message(round.done() ? "The log is empty" : "Waiting for output…");
            if (!round.done()) {
                if (first) moveTo(editor.getDocument().getTextLength());
                loader.after(3_000, () -> next(log, renderer, false));
            } else if (first && !errors.isEmpty()) {
                // A log that was already complete opens where it went wrong, a followed one stays at its end.
                moveTo(errors.getFirst());
            }
        }, e -> {
            if (editor.getDocument().getTextLength() == 0) message(e.getMessage());
            // Only a lost connection may come back.
            if (e.status == 0) loader.after(3_000, () -> next(log, renderer, first));
        });
    }

    private void showLog() {
        if (stepModel.isEmpty()) {
            setContent(editor.getComponent());
        } else {
            divided.setSecondComponent(editor.getComponent());
            setContent(divided);
        }
    }

    /** Replaces only what changed, so the selection stays and does not scroll the log. */
    private void showSteps(List<Stage> found) {
        for (int i = 0; i < found.size(); i++) {
            if (i >= stepModel.getSize()) stepModel.add(found.get(i));
            else if (!found.get(i).equals(stepModel.getElementAt(i))) stepModel.setElementAt(found.get(i), i);
        }
    }

    private void append(LogRenderer.Chunk chunk) {
        if (chunk.text().isEmpty()) return;
        Document document = editor.getDocument();
        int offset = document.getTextLength();
        Rectangle visible = editor.getScrollingModel().getVisibleArea();
        boolean atEnd = visible.y + visible.height >= editor.getContentComponent().getHeight();
        DocumentUtil.writeInRunUndoTransparentAction(() -> document.insertString(offset, chunk.text()));
        for (LogRenderer.Span span : chunk.spans()) {
            editor.getMarkupModel().addRangeHighlighter(
                offset + span.start(), offset + span.end(), HighlighterLayer.SYNTAX, span.type().getAttributes(), HighlighterTargetArea.EXACT_RANGE);
        }
        for (int error : chunk.errors()) errors.add(offset + error);
        for (int step : chunk.steps()) stepStarts.add(offset + step);
        if (offset > 0 && atEnd) moveTo(document.getTextLength());
    }

    private void showError(boolean next) {
        int caret = editor.getDocument().getLineStartOffset(editor.getCaretModel().getLogicalPosition().line);
        List<Integer> ahead = errors.stream().filter(it -> next ? it > caret : it < caret).toList();
        if (next) moveTo(ahead.isEmpty() ? errors.getFirst() : ahead.getFirst());
        else moveTo(ahead.isEmpty() ? errors.getLast() : ahead.getLast());
    }

    /** The first line of the step goes to the top. */
    private void showStep(int offset) {
        editor.getCaretModel().moveToOffset(offset);
        editor.getScrollingModel().scrollVertically(editor.offsetToXY(offset).y);
    }

    private void moveTo(int offset) {
        editor.getCaretModel().moveToOffset(offset);
        // The size of the editor is only known after the tab was laid out.
        editor.getComponent().revalidate();
        SwingUtilities.invokeLater(() -> {
            if (!editor.isDisposed()) editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
        });
    }

    private void message(String text) {
        setContent(new JBPanelWithEmptyText().withEmptyText(text));
    }

    @Override
    public void dispose() {
        loader.cancel();
        EditorFactory.getInstance().releaseEditor(editor);
    }

    private static final class StepRenderer extends ColoredListCellRenderer<Stage> {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends Stage> list, Stage value, int index, boolean selected, boolean hasFocus) {
            setIcon(value.status().icon());
            append(Ui.duration(value.end(System.currentTimeMillis()) - value.started()) + "  ", SimpleTextAttributes.GRAYED_ATTRIBUTES);
            append(value.title());
            setToolTipText(Ui.html(value.title()));
        }
    }
}
