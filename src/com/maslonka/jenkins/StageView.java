package com.maslonka.jenkins;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.JBTable;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.UIUtilities;
import com.intellij.util.ui.components.BorderLayoutPanel;

import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The last builds of a job as rows and their stages as columns, like the Stage View of Jenkins.
 * The builds are a second table in the row header, so they stay in place while the stages scroll sideways.
 */
final class StageView {
    private final Consumer<BuildRef> select;
    private final BiConsumer<BuildRef, Stage> openLog;
    private StageGrid grid = new StageGrid(List.of());
    private boolean updating;

    private final AbstractTableModel cellModel = new AbstractTableModel() {
        @Override
        public int getRowCount() {
            return grid.runs.size();
        }

        @Override
        public int getColumnCount() {
            return grid.columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return grid.columns.get(column).key().name();
        }

        @Override
        public Object getValueAt(int row, int column) {
            return grid.at(row, column);
        }
    };
    private final AbstractTableModel buildModel = new AbstractTableModel() {
        @Override
        public int getRowCount() {
            return grid.runs.size();
        }

        @Override
        public int getColumnCount() {
            return 1;
        }

        @Override
        public Object getValueAt(int row, int column) {
            return grid.runs.get(row);
        }
    };
    final JBTable cells = new JBTable(cellModel) {
        /** Few stages share the whole width, many of them scroll. */
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return getParent() != null && getPreferredSize().width < getParent().getWidth();
        }
    };
    private final JBTable builds = new JBTable(buildModel);
    private final JBLabel average = new JBLabel("", SwingConstants.RIGHT);
    private final JPanel corner;
    final JScrollPane component;

    /** {@code select} gets a build that was clicked. {@code openLog} gets the stage to open the log of, or null for the whole build. */
    StageView(Consumer<BuildRef> select, BiConsumer<BuildRef, Stage> openLog) {
        this.select = select;
        this.openLog = openLog;
        cells.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        cells.setCellSelectionEnabled(true);
        cells.setFillsViewportHeight(true);
        cells.setDefaultRenderer(Object.class, new CellRenderer());
        cells.getTableHeader().setDefaultRenderer(new HeaderRenderer());
        cells.getTableHeader().setReorderingAllowed(false);
        cells.getAccessibleContext().setAccessibleName("Stages of the last builds");

        // One selection for both tables, a selected build is a whole row.
        builds.setSelectionModel(cells.getSelectionModel());
        builds.setTableHeader(null);
        builds.setDefaultRenderer(Object.class, new BuildRenderer());
        builds.setPreferredScrollableViewportSize(new Dimension(JBUI.scale(170), 0));
        builds.getAccessibleContext().setAccessibleName("Last builds");
        for (JBTable table : List.of(cells, builds)) {
            table.setShowGrid(false);
            table.setIntercellSpacing(new Dimension(0, 0));
            table.setRowHeight(JBUI.scale(46));
            table.getSelectionModel().setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            table.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);
        }
        cells.getSelectionModel().addListSelectionListener(e -> {
            int row = cells.getSelectedRow();
            if (!updating && !e.getValueIsAdjusting() && row >= 0) this.select.accept(grid.runs.get(row).ref());
        });

        AnAction stageLog = Ui.action("Show Stage Log", AllIcons.Actions.ToggleVisibility, () -> selectedStage() != null, this::openStage);
        AnAction buildLog = Ui.action("Show Build Log", AllIcons.Actions.ToggleVisibility, () -> builds.getSelectedRow() >= 0, this::openBuild);
        stageLog.registerCustomShortcutSet(CommonShortcuts.ENTER, cells);
        buildLog.registerCustomShortcutSet(CommonShortcuts.ENTER, builds);
        PopupHandler.installPopupMenu(cells, new DefaultActionGroup(stageLog, buildLog), Ui.ID);
        PopupHandler.installPopupMenu(builds, new DefaultActionGroup(buildLog), Ui.ID);
        Ui.onDoubleClick(cells, this::openStage);
        Ui.onDoubleClick(builds, this::openBuild);

        JBLabel title = new JBLabel("Average stage times", SwingConstants.RIGHT);
        average.setForeground(UIUtil.getContextHelpForeground());
        average.setFont(JBUI.Fonts.smallFont());
        corner = new BorderLayoutPanel().addToCenter(title).addToBottom(average);
        corner.setBorder(JBUI.Borders.compound(JBUI.Borders.customLine(JBColor.border(), 0, 0, 1, 1), JBUI.Borders.empty(6, 8)));
        component = ScrollPaneFactory.createScrollPane(cells, true);
        component.setRowHeaderView(builds);
        component.setCorner(ScrollPaneConstants.UPPER_LEFT_CORNER, corner);
        show(List.of(), null);
    }

    void message(String text) {
        Ui.message(cells.getEmptyText(), text);
    }

    /** Builds that did not get to a stage are left out. */
    void show(List<Run> runs, BuildRef selected) {
        StageGrid old = grid;
        int column = cells.getSelectedColumn();
        updating = true;
        grid = new StageGrid(runs);
        boolean sameColumns = old.columns.stream().map(StageGrid.Column::key).toList().equals(grid.columns.stream().map(StageGrid.Column::key).toList());
        if (sameColumns) {
            cellModel.fireTableDataChanged();
            cells.getTableHeader().repaint();
        } else {
            cellModel.fireTableStructureChanged();
            for (int i = 0; i < grid.columns.size(); i++) {
                TableColumn shown = cells.getColumnModel().getColumn(i);
                shown.setMinWidth(JBUI.scale(70));
                shown.setPreferredWidth(JBUI.scale(96));
                shown.setMaxWidth(JBUI.scale(260));
            }
        }
        buildModel.fireTableDataChanged();
        if (sameColumns && column >= 0) cells.setColumnSelectionInterval(column, column);
        average.setText(grid.average == 0 ? " " : "Full run ~" + Ui.duration(grid.average));
        boolean filled = !grid.runs.isEmpty();
        component.getRowHeader().setVisible(filled);
        corner.setVisible(filled);
        updating = false;
        select(selected);
    }

    /** Marks a build without telling anybody. */
    void select(BuildRef ref) {
        int row = grid.row(ref);
        updating = true;
        if (row < 0) cells.getSelectionModel().clearSelection();
        else if (row != cells.getSelectedRow()) cells.getSelectionModel().setSelectionInterval(row, row);
        updating = false;
    }

    private Stage selectedStage() {
        int row = cells.getSelectedRow();
        int column = cells.getSelectedColumn();
        Stage stage = row < 0 || column < 0 ? null : grid.at(row, column);
        return stage == null || stage.status() == Status.SKIPPED ? null : stage;
    }

    private void openStage() {
        Stage stage = selectedStage();
        if (stage != null) openLog.accept(grid.runs.get(cells.getSelectedRow()).ref(), stage);
    }

    private void openBuild() {
        int row = builds.getSelectedRow();
        if (row >= 0) openLog.accept(grid.runs.get(row).ref(), null);
    }

    private Color background(boolean selected) {
        return selected ? UIUtil.getTableSelectionBackground(cells.hasFocus() || builds.hasFocus()) : cells.getBackground();
    }

    private static Color fill(Status status) {
        return switch (status) {
            case SUCCESS -> JBUI.CurrentTheme.Banner.SUCCESS_BACKGROUND;
            case UNSTABLE, WAITING -> JBUI.CurrentTheme.Banner.WARNING_BACKGROUND;
            case FAILED -> JBUI.CurrentTheme.Banner.ERROR_BACKGROUND;
            case RUNNING -> JBUI.CurrentTheme.Banner.INFO_BACKGROUND;
            case ABORTED, SKIPPED -> JBUI.CurrentTheme.Banner.NEUTRAL_MUTED_BACKGROUND;
        };
    }

    private static Color border(Status status) {
        return switch (status) {
            case SUCCESS -> JBUI.CurrentTheme.Banner.SUCCESS_BORDER_COLOR;
            case UNSTABLE, WAITING -> JBUI.CurrentTheme.Banner.WARNING_BORDER_COLOR;
            case FAILED -> JBUI.CurrentTheme.Banner.ERROR_BORDER_COLOR;
            case RUNNING -> JBUI.CurrentTheme.Banner.INFO_BORDER_COLOR;
            case ABORTED, SKIPPED -> JBUI.CurrentTheme.Banner.NEUTRAL_MUTED_BORDER_COLOR;
        };
    }

    /** A build: its state and name above the time it started. */
    private final class BuildRenderer extends BorderLayoutPanel implements TableCellRenderer {
        private final JBLabel name = new JBLabel();
        private final JBLabel time = new JBLabel();

        BuildRenderer() {
            name.setFont(JBUI.Fonts.label().asBold());
            time.setFont(JBUI.Fonts.smallFont());
            addToCenter(name);
            addToBottom(time);
            setBorder(JBUI.Borders.compound(JBUI.Borders.customLineRight(JBColor.border()), JBUI.Borders.empty(5, 8)));
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
            Run run = (Run) value;
            long now = System.currentTimeMillis();
            String duration = Ui.duration(run.status().active() ? now - run.started() : run.duration());
            boolean focused = cells.hasFocus() || builds.hasFocus();
            setBackground(StageView.this.background(selected));
            name.setIcon(run.status().icon());
            name.setText(run.name());
            name.setForeground(JBUI.CurrentTheme.Table.foreground(selected, focused));
            time.setText(DateFormatUtil.formatPrettyDateTime(run.started()));
            time.setForeground(selected && focused ? name.getForeground() : UIUtil.getContextHelpForeground());
            setToolTipText(StringUtil.escapeXmlEntities(run.name() + ": " + run.status().text + ", " + duration));
            getAccessibleContext().setAccessibleName(run.name() + ", " + run.status().text + ", " + time.getText());
            return this;
        }
    }

    /** A stage of a build as a tile in the colour of its state. */
    private final class CellRenderer extends JPanel implements TableCellRenderer {
        private Stage stage;
        private long average;
        private boolean marked;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
            stage = (Stage) value;
            average = grid.columns.get(column).average();
            marked = selected;
            setBackground(StageView.this.background(cells.isRowSelected(row)));
            setForeground(table.getForeground());
            String text = null;
            if (stage != null) {
                text = stage.name() + ": " + stage.status().text;
                if (stage.status() != Status.SKIPPED) text += ", " + Ui.duration(stage.working(System.currentTimeMillis()));
                if (stage.paused() > 0) text += ", waited for input " + Ui.duration(stage.paused());
                if (stage.status() != Status.SKIPPED) text += ". Double-click shows its steps and log.";
            }
            setToolTipText(text == null ? null : StringUtil.escapeXmlEntities(text));
            getAccessibleContext().setAccessibleName(text == null ? cells.getColumnName(column) + ": not reached" : text);
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (stage == null) return;
            Status status = stage.status();
            boolean skipped = status == Status.SKIPPED;
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                float gap = JBUI.scale(3);
                float arc = JBUI.scale(8);
                RoundRectangle2D tile = new RoundRectangle2D.Float(gap, gap, getWidth() - 2 * gap, getHeight() - 2 * gap, arc, arc);
                long time = stage.working(System.currentTimeMillis());
                if (!skipped) {
                    paint.setColor(StageView.fill(status));
                    paint.fill(tile);
                    if (status == Status.RUNNING && average > 0) {
                        // How far it is compared to the last builds.
                        Graphics2D done = (Graphics2D) paint.create();
                        done.clip(tile);
                        done.setColor(ColorUtil.withAlpha(status.color(), 0.25));
                        done.fillRect(0, 0, (int) (getWidth() * Math.min(1, (double) time / average)), getHeight());
                        done.dispose();
                    }
                }
                if (marked || !skipped) {
                    paint.setColor(marked ? JBUI.CurrentTheme.Focus.focusColor() : StageView.border(status));
                    paint.setStroke(new BasicStroke(JBUI.scale(marked ? 2 : 1)));
                    paint.draw(tile);
                }
                text(paint, status, skipped ? "–" : Ui.duration(time));
            } finally {
                paint.dispose();
            }
        }

        private void text(Graphics2D paint, Status status, String time) {
            // Success is what the colour already says, everything else gets its icon too.
            Icon icon = status == Status.SUCCESS || status == Status.SKIPPED ? null : status.icon();
            String waited = stage.paused() > 0 ? "waited " + Ui.duration(stage.paused()) : null;
            Font small = JBUI.Fonts.smallFont();
            FontMetrics metrics = getFontMetrics(getFont());
            int height = metrics.getHeight() + (waited == null ? 0 : getFontMetrics(small).getHeight());
            int space = icon == null ? 0 : icon.getIconWidth() + JBUI.scale(4);
            int x = (getWidth() - space - metrics.stringWidth(time)) / 2;
            int y = (getHeight() - height) / 2;
            if (icon != null) icon.paintIcon(this, paint, x, y + (metrics.getHeight() - icon.getIconHeight()) / 2);
            paint.setFont(getFont());
            paint.setColor(status == Status.SKIPPED ? UIUtil.getContextHelpForeground() : getForeground());
            paint.drawString(time, x + space, y + metrics.getAscent());
            if (waited == null) return;
            FontMetrics smaller = getFontMetrics(small);
            String shown = UIUtilities.clipStringIfNecessary(this, smaller, waited, getWidth() - JBUI.scale(12));
            paint.setFont(small);
            paint.setColor(UIUtil.getContextHelpForeground());
            paint.drawString(shown, (getWidth() - smaller.stringWidth(shown)) / 2, y + metrics.getHeight() + smaller.getAscent());
        }
    }

    /** The name of a stage, its average time and which part of a whole build that is. */
    private final class HeaderRenderer extends JPanel implements TableCellRenderer {
        private int column;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean hasFocus, int row, int column) {
            this.column = table.convertColumnIndexToModel(column);
            StageGrid.Column shown = grid.columns.get(this.column);
            setBackground(cells.getBackground());
            setBorder(JBUI.Borders.customLine(JBColor.border(), 0, 0, 1, 0));
            String text = shown.key().name() + (shown.average() == 0 ? "" : ", " + Ui.duration(shown.average()) + " on average");
            setToolTipText(StringUtil.escapeXmlEntities(text));
            getAccessibleContext().setAccessibleName(text);
            return this;
        }

        @Override
        public Dimension getPreferredSize() {
            int text = 2 * getFontMetrics(JBUI.Fonts.label().asBold()).getHeight() + getFontMetrics(JBUI.Fonts.smallFont()).getHeight();
            return new Dimension(JBUI.scale(96), text + JBUI.scale(26));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D paint = (Graphics2D) g.create();
            try {
                GraphicsUtil.setupAAPainting(paint);
                StageGrid.Column shown = grid.columns.get(column);
                int space = getWidth() - JBUI.scale(16);
                Font bold = JBUI.Fonts.label().asBold();
                FontMetrics metrics = getFontMetrics(bold);
                List<String> lines = lines(shown.key().name(), metrics, space);
                // A short name sits right above its average.
                int y = JBUI.scale(6) + (2 - lines.size()) * metrics.getHeight() / 2;
                paint.setFont(bold);
                paint.setColor(cells.getForeground());
                for (String line : lines) {
                    paint.drawString(line, (getWidth() - metrics.stringWidth(line)) / 2, y + metrics.getAscent());
                    y += metrics.getHeight();
                }
                Font small = JBUI.Fonts.smallFont();
                FontMetrics smaller = getFontMetrics(small);
                String average = shown.average() == 0 ? "–" : Ui.duration(shown.average());
                y = JBUI.scale(8) + 2 * metrics.getHeight();
                paint.setFont(small);
                paint.setColor(UIUtil.getContextHelpForeground());
                paint.drawString(average, (getWidth() - smaller.stringWidth(average)) / 2, y + smaller.getAscent());

                int thickness = JBUI.scale(4);
                int left = JBUI.scale(8);
                y += smaller.getHeight() + JBUI.scale(5);
                paint.setColor(JBColor.border());
                paint.fillRoundRect(left, y, space, thickness, thickness, thickness);
                if (shown.average() > 0) {
                    double[] share = grid.share(column);
                    int size = Math.max(thickness, (int) Math.round((share[1] - share[0]) * space));
                    paint.setColor(Status.RUNNING.color());
                    paint.fillRoundRect(left + Math.min((int) (share[0] * space), space - size), y, size, thickness, thickness, thickness);
                }
            } finally {
                paint.dispose();
            }
        }

        /** At most two lines, the second one is cut when it is too long. */
        private List<String> lines(String text, FontMetrics metrics, int space) {
            if (metrics.stringWidth(text) <= space) return List.of(text);
            int cut = -1;
            for (int i = text.indexOf(' '); i > 0 && metrics.stringWidth(text.substring(0, i)) <= space; i = text.indexOf(' ', i + 1)) cut = i;
            if (cut < 0) return List.of(UIUtilities.clipStringIfNecessary(this, metrics, text, space));
            return List.of(text.substring(0, cut), UIUtilities.clipStringIfNecessary(this, metrics, text.substring(cut + 1), space));
        }
    }
}
