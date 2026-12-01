package com.optona.portkiller;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumnModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The tool window: a searchable table of the listening ports with Refresh and Kill. */
final class PortKillerPanel extends SimpleToolWindowPanel {

    private static final String[] COLUMNS = {"Port", "PID", "Process", "Address", "Command"};

    private final Project project;
    private final Model model = new Model();
    private final JBTable table = new JBTable(model);
    private final TableRowSorter<Model> sorter = new TableRowSorter<>(model);
    private final SearchTextField search = new SearchTextField(false);
    private final JBLabel status = new JBLabel(" ");
    private boolean scanning;
    private int generation;

    PortKillerPanel(Project project) {
        super(true, true);
        this.project = project;

        table.setRowSorter(sorter);
        table.setShowGrid(false);
        table.setAutoResizeMode(JBTable.AUTO_RESIZE_LAST_COLUMN);
        table.getEmptyText().setText("No listening ports");
        TableColumnModel columns = table.getColumnModel();
        int[] widths = {70, 70, 180, 130, 600};
        for (int i = 0; i < widths.length; i++) columns.getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        columns.getColumn(0).setCellRenderer(new LeftRenderer());
        columns.getColumn(1).setCellRenderer(new LeftRenderer());
        columns.getColumn(4).setCellRenderer(new TooltipRenderer());

        DumbAwareAction refresh = new DumbAwareAction("Refresh", "List the listening ports again", AllIcons.Actions.Refresh) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                refresh();
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(!scanning);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        DumbAwareAction kill = new DumbAwareAction("Kill Process", "Kill the selected processes", AllIcons.Actions.Suspend) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                killSelected();
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(table.getSelectedRowCount() > 0);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        DumbAwareAction copyPid = new DumbAwareAction("Copy PID") {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                List<PortEntry> selection = selection();
                if (!selection.isEmpty()) {
                    CopyPasteManager.getInstance().setContents(new StringSelection(Long.toString(selection.get(0).pid())));
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(table.getSelectedRowCount() == 1);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        kill.registerCustomShortcutSet(KeyEvent.VK_DELETE, 0, table);
        refresh.registerCustomShortcutSet(new com.intellij.openapi.actionSystem.CustomShortcutSet(
                KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0)), this);

        DefaultActionGroup toolbarGroup = new DefaultActionGroup(refresh, kill);
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("MyDebugPortKiller", toolbarGroup, true);
        toolbar.setTargetComponent(table);
        PopupHandler.installPopupMenu(table, new DefaultActionGroup(kill, copyPid), "MyDebugPortKillerPopup");

        search.getTextEditor().getEmptyText().setText("Port, PID, process or command");
        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent e) {
                applyFilter();
            }
        });

        JPanel top = new JPanel(new BorderLayout());
        top.add(toolbar.getComponent(), BorderLayout.WEST);
        top.add(search, BorderLayout.CENTER);
        setToolbar(top);

        status.setBorder(JBUI.Borders.empty(2, 8));
        JPanel center = new JPanel(new BorderLayout());
        center.add(ScrollPaneFactory.createScrollPane(table, true), BorderLayout.CENTER);
        center.add(status, BorderLayout.SOUTH);
        setContent(center);

        refresh();
    }

    JComponent preferredFocus() {
        return search.getTextEditor();
    }

    private void refresh() {
        if (scanning) return;
        scanning = true;
        int mine = ++generation;
        status.setText("Scanning…");
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<PortEntry> rows = new ArrayList<>();
            String error = null;
            try {
                rows = PortScanner.scan();
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            List<PortEntry> shown = rows;
            String failure = error;
            onUi(() -> {
                scanning = false;
                if (mine != generation) return;
                model.setRows(shown);
                updateStatus(failure);
            });
            // Second step, Windows only: the command lines arrive a moment later.
            Map<Long, String> commandLines = PortScanner.windowsCommandLines(rows);
            if (!commandLines.isEmpty()) {
                onUi(() -> {
                    if (mine == generation) model.setCommands(commandLines);
                });
            }
        });
    }

    private void onUi(Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) runnable.run();
        }, ModalityState.any());
    }

    private void updateStatus(String failure) {
        if (failure != null) {
            status.setText("Could not list the ports: " + failure);
            return;
        }
        int total = model.getRowCount();
        int visible = table.getRowCount();
        status.setText(visible == total
                ? total + (total == 1 ? " listening port" : " listening ports")
                : visible + " of " + total + " listening ports");
    }

    private void applyFilter() {
        String text = search.getText().trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            sorter.setRowFilter(null);
        } else {
            sorter.setRowFilter(new RowFilter<Model, Integer>() {
                @Override
                public boolean include(Entry<? extends Model, ? extends Integer> entry) {
                    PortEntry e = model.rows.get(entry.getIdentifier());
                    return Integer.toString(e.port()).contains(text) || Long.toString(e.pid()).contains(text)
                            || e.processName().toLowerCase(Locale.ROOT).contains(text)
                            || e.command().toLowerCase(Locale.ROOT).contains(text);
                }
            });
        }
        updateStatus(null);
    }

    private List<PortEntry> selection() {
        List<PortEntry> result = new ArrayList<>();
        for (int viewRow : table.getSelectedRows()) result.add(model.rows.get(table.convertRowIndexToModel(viewRow)));
        return result;
    }

    private void killSelected() {
        List<PortEntry> selection = selection();
        if (!selection.isEmpty()) KillFlow.confirmAndKill(project, selection, this::refresh);
    }

    private static final class Model extends AbstractTableModel {
        private List<PortEntry> rows = new ArrayList<>();

        void setRows(List<PortEntry> newRows) {
            rows = new ArrayList<>(newRows);
            fireTableDataChanged();
        }

        void setCommands(Map<Long, String> commandLines) {
            for (int i = 0; i < rows.size(); i++) {
                String commandLine = commandLines.get(rows.get(i).pid());
                if (commandLine != null && !commandLine.equals(rows.get(i).command())) {
                    rows.set(i, rows.get(i).withCommand(commandLine));
                    fireTableCellUpdated(i, 4); // keeps the selection
                }
            }
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 0 ? Integer.class : column == 1 ? Long.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            PortEntry e = rows.get(row);
            return switch (column) {
                case 0 -> e.port();
                case 1 -> e.pid();
                case 2 -> e.processName();
                case 3 -> e.address();
                default -> e.command();
            };
        }
    }

    /** Numbers are left-aligned, so the narrow columns read like the rest of the table. */
    private static final class LeftRenderer extends DefaultTableCellRenderer {
        LeftRenderer() {
            setHorizontalAlignment(LEFT);
        }
    }

    /** Long command lines are cut by the column; the tooltip shows all of it. */
    private static final class TooltipRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(javax.swing.JTable t, Object value, boolean selected,
                                                       boolean focused, int row, int column) {
            Component c = super.getTableCellRendererComponent(t, value, selected, focused, row, column);
            String text = value == null ? "" : value.toString();
            setToolTipText(text.isEmpty() ? null : text);
            return c;
        }
    }
}
