package com.maslonka.jenkins;

import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** The stages of a build as bars on a common time axis. A stage opens to show its steps. */
final class Timeline {
    /** A stage, a step when it has an {@code owner}, or only a {@code note} below its owner when {@code stage} is null. */
    record Row(Stage stage, Stage owner, String note) {}

    private final Consumer<Stage> load;
    private final Set<String> open = new HashSet<>();
    private final Map<String, List<Stage>> steps = new HashMap<>();
    private final BarRenderer bar = new BarRenderer();
    private final Cell cell = new Cell();
    private final TableCellRenderer names = (_, _, selected, _, index, _) -> name(model().getItem(index), selected);
    private final TableCellRenderer times = (table, value, selected, _, _, _) ->
        cell.start((JComponent) table, selected).toRight().add(String.valueOf(value), Look.GRAY, JBUI.Fonts.smallFont()).done(null);
    private final ListTableModel<Row> model = new ListTableModel<>(
        new ColumnInfo<Row, String>("Stage") {
            @Override
            public String valueOf(Row row) {
                return row.stage() == null ? row.note() : row.stage().title();
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                return names;
            }
        },
        new ColumnInfo<Row, String>("Timeline") {
            @Override
            public String valueOf(Row row) {
                return "";
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                bar.stage = row.stage();
                return bar;
            }
        },
        new ColumnInfo<Row, String>("Time") {
            @Override
            public String valueOf(Row row) {
                Stage stage = row.stage();
                return stage == null || stage.status() == Status.SKIPPED ? "" : Ui.duration(stage.end(System.currentTimeMillis()) - stage.started());
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                return times;
            }
        }
    );
    final TableView<Row> table = new TableView<>(model);

    private List<Stage> stages = List.of();
    /** The build is the axis of all bars. */
    private long start;
    private long end = 1;

    /** {@code load} is asked for the steps of a stage that was opened. */
    Timeline(Consumer<Stage> load) {
        this.load = load;
        table.getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getAccessibleContext().setAccessibleName("Stages");
        table.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        table.getColumnModel().getColumn(0).setPreferredWidth(JBUI.scale(210));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(400));
        table.getColumnModel().getColumn(1).setHeaderRenderer(new AxisHeader());
        FlatHeader.install(table, 4, true);
        TableColumn duration = table.getColumnModel().getColumn(2);
        duration.setPreferredWidth(JBUI.scale(80));
        duration.setMinWidth(JBUI.scale(70));
        duration.setMaxWidth(JBUI.scale(90));
        table.addMouseListener(new MouseAdapter() {
            private Stage pressed;

            private Stage at(MouseEvent e) {
                int index = table.rowAtPoint(e.getPoint());
                return index < 0 || model.getItem(index).owner() != null ? null : model.getItem(index).stage();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                pressed = e.getButton() != MouseEvent.BUTTON1 || e.isPopupTrigger() || e.getClickCount() > 1 ? null : at(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                Stage stage = at(e);
                if (stage != null && pressed != null && stage.id().equals(pressed.id())) toggle(stage, !open.contains(stage.id()));
            }
        });
        key(KeyEvent.VK_RIGHT, "openSteps", true);
        key(KeyEvent.VK_LEFT, "closeSteps", false);
    }

    private void key(int code, String name, boolean expand) {
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, 0), name);
        table.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                Row row = table.getSelectedObject();
                if (row != null) toggle(row.owner() == null ? row.stage() : row.owner(), expand);
            }
        });
    }

    private ListTableModel<Row> model() {
        return model;
    }

    /** The selected stage or step, null when there is none. */
    Row selected() {
        Row row = table.getSelectedObject();
        return row == null || row.stage() == null ? null : row;
    }

    List<Stage> expanded() {
        return stages.stream().filter(it -> open.contains(it.id())).toList();
    }

    void message(String text) {
        Ui.message(table.getEmptyText(), text);
    }

    private void toggle(Stage stage, boolean expand) {
        if (stage.status() == Status.SKIPPED) return;
        if (!expand) open.remove(stage.id());
        else if (open.add(stage.id())) load.accept(stage);
        update(expand ? null : stage);
    }

    /** A null {@code build} forgets everything about the last one. */
    void show(Build build, List<Stage> stages) {
        if (build == null) {
            open.clear();
            steps.clear();
        }
        this.stages = stages;
        long now = System.currentTimeMillis();
        start = stages.stream().mapToLong(Stage::started).min().orElse(0);
        end = stages.stream().mapToLong(it -> it.end(now)).max().orElse(1);
        if (build != null) {
            // Waiting in the queue is not part of a stage, so the first stage can start later than the build.
            start = stages.isEmpty() ? build.started() : Math.min(start, build.started());
            end = Math.max(end, build.status().active() ? now : build.started() + build.duration());
        }
        update(null);
    }

    void showSteps(String stage, List<Stage> found) {
        steps.put(stage, found);
        update(null);
    }

    /** Selects {@code select}, or what was selected before when it is null. */
    private void update(Stage select) {
        Row old = table.getSelectedObject();
        String id = select != null ? select.id() : old == null || old.stage() == null ? null : old.stage().id();
        String owner = select != null || old == null || old.owner() == null ? null : old.owner().id();
        List<Row> rows = new ArrayList<>();
        for (Stage stage : stages) {
            rows.add(new Row(stage, null, ""));
            if (!open.contains(stage.id())) continue;
            List<Stage> found = steps.get(stage.id());
            if (found == null) rows.add(new Row(null, stage, "Loading…"));
            else if (found.isEmpty()) rows.add(new Row(null, stage, "No steps"));
            else for (Stage step : found) rows.add(new Row(step, stage, ""));
        }
        model.setItems(rows);
        // The table forgets them with its rows.
        for (int i = 0; i < rows.size(); i++) table.setRowHeight(i, JBUI.scale(rows.get(i).owner() == null ? 34 : 28));
        for (int i = 0; id != null && i < rows.size(); i++) {
            Row row = rows.get(i);
            boolean same = row.stage() != null && row.stage().id().equals(id) && Objects.equals(row.owner() == null ? null : row.owner().id(), owner);
            if (same) table.setRowSelectionInterval(i, i);
        }
    }

    private Cell name(Row row, boolean selected) {
        Stage stage = row.stage();
        String text = stage == null ? row.note() : stage.title();
        cell.start(table, selected).left(row.owner() == null ? 4 : 30).front(stage == null ? null : stage.status().icon());
        if (stage == null || stage.status() == Status.SKIPPED) return cell.gray(text).done(null);
        cell.plain(text);
        // A stage says behind its name that it opens.
        if (row.owner() == null) cell.after(open.contains(stage.id()) ? UIUtil.getTreeExpandedIcon() : UIUtil.getTreeCollapsedIcon());
        return cell.done(Ui.html(stage.status().text + ": " + text));
    }

    private final class BarRenderer extends JComponent implements TableCellRenderer {
        private Stage stage;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
            setBackground(selected ? Look.SELECTED : table.getBackground());
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            int width = getWidth();
            int height = getHeight();
            g.setColor(getBackground());
            g.fillRect(0, 0, width, height);
            g.setColor(Look.LINE);
            for (int quarter = 0; quarter < 4; quarter++) g.fillRect(width * quarter / 4, 0, 1, height);
            if (stage == null || stage.status() == Status.SKIPPED) return;
            double scale = (double) width / Math.max(1, end - start);
            // A stage of a few milliseconds still has to be visible.
            int size = Math.max(JBUI.scale(3), (int) ((stage.end(System.currentTimeMillis()) - stage.started()) * scale));
            int from = Math.max(0, Math.min((int) ((stage.started() - start) * scale), width - size));
            int thickness = Math.min(JBUI.scale(8), height);
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                paint.setColor(stage.status().color());
                paint.fillRoundRect(from, (height - thickness) / 2, Math.min(size, width), thickness, JBUI.scale(4), JBUI.scale(4));
            } finally {
                paint.dispose();
            }
        }
    }
}
