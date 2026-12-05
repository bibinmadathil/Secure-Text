import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.JTableHeader;
import java.awt.*;
import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * HistoryPage - shows the operation log (see {@link HistoryLog}) as a table, newest first,
 * with a filter, "clear history" and "open log file".
 */
public class HistoryPage extends JPanel {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.getDefault()).withZone(ZoneId.systemDefault());

    private final HistoryLog log = HistoryLog.get();
    private final List<HistoryLog.Entry> shown = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JPanel cards = new JPanel(new CardLayout());
    private final Ui.InfoView empty = new Ui.InfoView();
    private final JLabel count = Ui.label(" ", Ui.Role.SMALL);
    private final Ui.Segmented filter = new Ui.Segmented(
            new String[] {"All", "Encrypt", "Decrypt"}, new String[] {"clock", "lock", "unlock"});

    public HistoryPage() {
        super(new BorderLayout(0, 16));
        setOpaque(false);

        // toolbar
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setOpaque(false);
        JPanel leftBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        leftBar.setOpaque(false);
        leftBar.add(filter);
        bar.add(leftBar, BorderLayout.WEST);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        Ui.Button openLog = new Ui.Button("Open log file", "open", Ui.Kind.SECONDARY);
        Ui.Button clear = new Ui.Button("Clear history", "trash", Ui.Kind.DANGER);
        openLog.addActionListener(e -> openLogFile());
        clear.addActionListener(e -> clearHistory());
        buttons.add(openLog);
        buttons.add(clear);
        bar.add(buttons, BorderLayout.EAST);

        // table
        table.setRowHeight(40);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.setFocusable(false);
        table.setRowSelectionAllowed(false);
        table.setOpaque(false);
        table.setDefaultRenderer(Object.class, new CellRenderer());
        JTableHeader header = table.getTableHeader();
        header.setReorderingAllowed(false);
        header.setDefaultRenderer(new HeaderRenderer());
        int[] widths = {170, 90, 80, 280, 90, 120, 80};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        JScrollPane scroll = Ui.scroll(table);
        scroll.setColumnHeaderView(header);              // attach explicitly so it also shows before the window is displayed
        scroll.getColumnHeader().setOpaque(false);

        empty.setContent("clock", "No activity yet",
                "Every encryption, decryption and save will be listed here. Passwords and file contents are never recorded.");
        cards.setOpaque(false);
        cards.add(scroll, "table");
        cards.add(empty, "empty");

        Ui.Card card = new Ui.Card(new BorderLayout(0, 10));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(count, BorderLayout.WEST);
        card.add(top, BorderLayout.NORTH);
        card.add(cards, BorderLayout.CENTER);

        JPanel body = new JPanel(new BorderLayout(0, 14));
        body.setOpaque(false);
        body.add(bar, BorderLayout.NORTH);
        body.add(card, BorderLayout.CENTER);
        add(body, BorderLayout.CENTER);

        filter.addChangeListener(e -> reload());
        log.addListener(this::reload);
        reload();
    }

    void reload() {
        shown.clear();
        List<HistoryLog.Entry> all = log.entries();
        int sel = filter.getSelectedIndex();
        for (int i = all.size() - 1; i >= 0; i--) {                 // newest first
            HistoryLog.Entry e = all.get(i);
            if (sel == 1 && !e.action().equals("ENCRYPT")) continue;
            if (sel == 2 && !(e.action().equals("DECRYPT") || e.action().equals("UNPACK"))) continue;
            shown.add(e);
        }
        model.fireTableDataChanged();
        count.setText(all.isEmpty() ? " " : shown.size() + " of " + all.size() + " operations");
        ((CardLayout) cards.getLayout()).show(cards, shown.isEmpty() ? "empty" : "table");
        if (shown.isEmpty() && !all.isEmpty()) {
            empty.setContent("clock", "Nothing matches this filter", "Switch back to \"All\" to see every operation.");
        } else if (all.isEmpty()) {
            empty.setContent("clock", "No activity yet",
                    "Every encryption, decryption and save will be listed here. Passwords and file contents are never recorded.");
        }
    }

    int visibleRows() { return shown.size(); }

    private void clearHistory() {
        int a = JOptionPane.showConfirmDialog(this, "Delete the whole history log? This cannot be undone.\n"
                + "(Your encrypted files are not affected.)", "Clear history", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        if (a == JOptionPane.YES_OPTION) log.clear();
    }

    private void openLogFile() {
        if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return;
        try {
            if (java.nio.file.Files.exists(log.file())) Desktop.getDesktop().open(log.file().toFile());
            else JOptionPane.showMessageDialog(this, "The log file does not exist yet.", "History", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, "Could not open the log file:\n" + log.file(), "History", JOptionPane.ERROR_MESSAGE);
        }
    }

    // ------------------------------------------------------------------

    private class Model extends AbstractTableModel {
        private final String[] cols = {"When", "Action", "Type", "Name", "Size", "Result", "Took"};

        public int getRowCount() { return shown.size(); }
        public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        public Object getValueAt(int r, int c) {
            HistoryLog.Entry e = shown.get(r);
            return switch (c) {
                case 0 -> WHEN.format(e.time());
                case 1 -> capitalize(e.action());
                case 2 -> e.kind();
                case 3 -> e.name();
                case 4 -> e.size() > 0 ? FileOperationPanel.humanSize(e.size()) : "-";
                case 5 -> e;                                         // rendered as a chip
                default -> e.millis() > 0 ? FileOperationPanel.formatMillis(e.millis()) : "-";
            };
        }
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : s.charAt(0) + s.substring(1).toLowerCase();
    }

    private class HeaderRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
            JLabel l = (JLabel) super.getTableCellRendererComponent(t, v, false, false, r, c);
            l.setFont(Theme.font(11f, Font.BOLD));
            l.setForeground(Theme.muted());
            l.setBackground(Theme.card());
            l.setText(String.valueOf(v).toUpperCase());
            l.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.border()),
                    BorderFactory.createEmptyBorder(8, 8, 8, 8)));
            return l;
        }
    }

    private class CellRenderer extends DefaultTableCellRenderer {
        private final Chip chip = new Chip();

        @Override
        public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
            if (c == 5 && v instanceof HistoryLog.Entry e) {
                chip.set(e.result(), e.detail());
                return chip;
            }
            JLabel l = (JLabel) super.getTableCellRendererComponent(t, v, false, false, r, c);
            l.setOpaque(false);
            l.setFont(Theme.font(13f, c == 3 ? Font.BOLD : Font.PLAIN));
            l.setForeground(c == 3 || c == 1 ? Theme.text() : Theme.muted());
            l.setToolTipText(c == 3 ? String.valueOf(v) : null);
            l.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Ui.alpha(Theme.border(), 130)),
                    BorderFactory.createEmptyBorder(0, 8, 0, 8)));
            return l;
        }
    }

    /** Coloured result pill (Success / Failed / Cancelled). */
    private static class Chip extends JComponent {
        private String text = "";
        private Color color = Color.GRAY;

        void set(String result, String detail) {
            switch (result) {
                case HistoryLog.SUCCESS -> { text = "Success"; color = Theme.ok(); }
                case HistoryLog.FAILED -> { text = "Failed"; color = Theme.err(); }
                default -> { text = "Cancelled"; color = Theme.warn(); }
            }
            setToolTipText(detail == null || detail.isEmpty() || result.equals(HistoryLog.SUCCESS) ? null : detail);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Ui.hq(g);
            g2.setColor(Ui.alpha(Theme.border(), 130));
            g2.fillRect(0, getHeight() - 1, getWidth(), 1);
            g2.setFont(Theme.font(12f, Font.BOLD));
            FontMetrics fm = g2.getFontMetrics();
            int w = fm.stringWidth(text) + 22, h = 24;
            int x = 8, y = (getHeight() - h) / 2;
            g2.setColor(Ui.alpha(color, 36));
            g2.fillRoundRect(x, y, w, h, h, h);
            g2.setColor(color);
            g2.fillOval(x + 8, y + h / 2 - 3, 6, 6);
            g2.drawString(text, x + 18, y + (h - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }
}
