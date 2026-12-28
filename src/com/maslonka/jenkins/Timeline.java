package com.maslonka.jenkins;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.RowIcon;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.EmptyIcon;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;

import javax.swing.AbstractAction;
import javax.swing.Icon;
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
    private final ListTableModel<Row> model = new ListTableModel<>(
        new ColumnInfo<Row, String>("Stage") {
            @Override
            public String valueOf(Row row) {
                return row.stage() == null ? row.note() : row.stage().title();
            }

            @Override
            public TableCellRenderer getRenderer(Row row) {
                return new NameRenderer(row);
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
        new ColumnInfo<Row, String>("Duration") {
            @Override
            public String valueOf(Row row) {
                Stage stage = row.stage();
                return stage == null || stage.status() == Status.SKIPPED ? "" : Ui.duration(stage.end(System.currentTimeMillis()) - stage.started());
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
        table.setShowGrid(false);
        table.getAccessibleContext().setAccessibleName("Stages");
        table.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        table.getColumnModel().getColumn(0).setPreferredWidth(JBUI.scale(240));
        table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(360));
        TableColumn duration = table.getColumnModel().getColumn(2);
        duration.setPreferredWidth(JBUI.scale(90));
        duration.setMinWidth(JBUI.scale(70));
        duration.setMaxWidth(JBUI.scale(130));
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int index = table.rowAtPoint(e.getPoint());
                if (index < 0 || e.getButton() != MouseEvent.BUTTON1 || table.columnAtPoint(e.getPoint()) != 0) return;
                Row row = model.getItem(index);
                boolean arrow = e.getX() < UIUtil.getTreeCollapsedIcon().getIconWidth() + JBUI.scale(6);
                if (arrow && row.stage() != null && row.owner() == null) toggle(row.stage(), !open.contains(row.stage().id()));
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
        for (int i = 0; id != null && i < rows.size(); i++) {
            Row row = rows.get(i);
            boolean same = row.stage() != null && row.stage().id().equals(id) && Objects.equals(row.owner() == null ? null : row.owner().id(), owner);
            if (same) table.setRowSelectionInterval(i, i);
        }
    }

    private final class NameRenderer extends ColoredTableCellRenderer {
        private final Row row;

        NameRenderer(Row row) {
            this.row = row;
        }

        @Override
        protected void customizeCellRenderer(@NotNull JTable table, Object value, boolean selected, boolean hasFocus, int index, int column) {
            Stage stage = row.stage();
            boolean gray = stage == null || stage.status() == Status.SKIPPED;
            Icon collapsed = UIUtil.getTreeCollapsedIcon();
            Icon none = EmptyIcon.create(collapsed);
            List<Icon> icons = new ArrayList<>();
            if (row.owner() != null) icons.add(none);
            icons.add(row.owner() != null || gray ? none : open.contains(stage.id()) ? UIUtil.getTreeExpandedIcon() : collapsed);
            if (stage != null) icons.add(stage.status().icon());
            RowIcon icon = new RowIcon(icons.size(), com.intellij.ui.icons.RowIcon.Alignment.CENTER);
            for (int i = 0; i < icons.size(); i++) icon.setIcon(icons.get(i), i);
            setIcon(icon);
            // Extends the selection under the icon.
            setFocusBorderAroundIcon(true);
            append(String.valueOf(value), gray ? SimpleTextAttributes.GRAYED_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
            setToolTipText(stage == null ? null : stage.status().text + ": " + StringUtil.escapeXmlEntities(stage.title()));
        }
    }

    private final class BarRenderer extends JComponent implements TableCellRenderer {
        private Stage stage;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
            setBackground(selected ? UIUtil.getTableSelectionBackground(table.hasFocus()) : table.getBackground());
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            int width = getWidth();
            int height = getHeight();
            g.setColor(getBackground());
            g.fillRect(0, 0, width, height);
            g.setColor(JBColor.border());
            for (int quarter = 0; quarter < 4; quarter++) g.fillRect(width * quarter / 4, 0, 1, height);
            if (stage == null || stage.status() == Status.SKIPPED) return;
            double scale = (double) width / Math.max(1, end - start);
            // A stage of a few milliseconds still has to be visible.
            int size = Math.max(JBUI.scale(3), (int) ((stage.end(System.currentTimeMillis()) - stage.started()) * scale));
            int from = Math.max(0, Math.min((int) ((stage.started() - start) * scale), width - size));
            int thickness = Math.min(JBUI.scale(10), height);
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
