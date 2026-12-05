import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * SecureTextApp - desktop entry point.
 *
 * A sidebar switches between the tool pages (Text, Images, Videos, Files, Folders), the History
 * page and Settings. Each tool page has an Encrypt / Decrypt toggle; every screen is a
 * {@link FileOperationPanel} with its own {@link FileCrypto} engine, so operations running in
 * different tabs never share key material. The sidebar collapses to icons on narrow windows.
 */
public class SecureTextApp {

    public static void main(String[] args) {
        Theme.install();
        SwingUtilities.invokeLater(SecureTextApp::showWindow);
    }

    private static void showWindow() {
        Content content;
        try {
            content = new Content();
        } catch (GeneralSecurityException e) {
            JOptionPane.showMessageDialog(null, "Startup failed: " + e.getMessage(), "SecureText", JOptionPane.ERROR_MESSAGE);
            return;
        }
        JFrame frame = new JFrame("SecureText - File Encryption");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setContentPane(content);
        frame.setMinimumSize(new Dimension(900, 620));
        Rectangle screen = GraphicsEnvironment.isHeadless() ? new Rectangle(0, 0, 1920, 1080)
                : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        frame.setSize(Math.min(1240, screen.width - 40), Math.min(860, screen.height - 20));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    // ------------------------------------------------------------------

    /** The whole window content (also used by headless layout tests). */
    static final class Content extends JPanel {
        private static final int COMPACT_BELOW = 1020;

        private final CardLayout pages = new CardLayout();
        private final JPanel pageHost = new JPanel(pages);
        private final Sidebar sidebar;
        private final Map<FileOperationPanel.Kind, ToolPage> toolPages = new EnumMap<>(FileOperationPanel.Kind.class);
        private final HistoryPage historyPage;
        private final SettingsPage settingsPage;

        Content() throws GeneralSecurityException {
            super(new BorderLayout());
            pageHost.setOpaque(false);
            Map<String, String[]> nav = new LinkedHashMap<>();   // id -> {title, icon}

            for (FileOperationPanel.Kind kind : FileOperationPanel.Kind.values()) {
                ToolPage page = new ToolPage(kind);
                toolPages.put(kind, page);
                pageHost.add(page, kind.name());
                nav.put(kind.name(), new String[] {kind.title, kind.icon});
            }
            historyPage = new HistoryPage();
            pageHost.add(new SimplePage("clock", "History", "Everything you encrypted, decrypted or saved", historyPage), "HISTORY");
            nav.put("HISTORY", new String[] {"History", "clock"});
            settingsPage = new SettingsPage(this::refreshTheme);
            pageHost.add(new SimplePage("gear", "Settings", "Appearance, key files and how SecureText works",
                    settingsPage), "SETTINGS");
            nav.put("SETTINGS", new String[] {"Settings", "gear"});

            sidebar = new Sidebar(nav, this::showPage, this::refreshTheme);
            add(sidebar, BorderLayout.WEST);
            add(pageHost, BorderLayout.CENTER);
            showPage(FileOperationPanel.Kind.TEXT.name());

            addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) { sidebar.setCompact(getWidth() < COMPACT_BELOW); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(Theme.bg());
            g.fillRect(0, 0, getWidth(), getHeight());
        }

        void showPage(String id) {
            pages.show(pageHost, id);
            sidebar.select(id);
        }

        void refreshTheme() {
            sidebar.syncTheme();
            settingsPage.syncTheme();
            SwingUtilities.updateComponentTreeUI(this);
            repaint();
        }

        FileOperationPanel panel(FileOperationPanel.Kind kind, FileOperationPanel.Mode mode) {
            return toolPages.get(kind).panel(mode);
        }

        ToolPage toolPage(FileOperationPanel.Kind kind) { return toolPages.get(kind); }

        HistoryPage history() { return historyPage; }

        boolean isCompact() { return sidebar.compact; }

        void updateCompactNow() { sidebar.setCompact(getWidth() < COMPACT_BELOW); }
    }

    // ------------------------------------------------------------------
    // Pages
    // ------------------------------------------------------------------

    private static class Page extends JPanel {
        Page() { super(new BorderLayout()); setOpaque(false); }
    }

    /** Banner + Encrypt/Decrypt toggle + the two panels. */
    static final class ToolPage extends Page {
        private final FileOperationPanel.Kind kind;
        private final Ui.Banner banner;
        private final Ui.Segmented toggle = new Ui.Segmented(new String[] {"Encrypt", "Decrypt"}, new String[] {"lock", "unlock"});
        private final JPanel cards = new JPanel(new CardLayout());
        private final Map<FileOperationPanel.Mode, FileOperationPanel> panels = new EnumMap<>(FileOperationPanel.Mode.class);

        ToolPage(FileOperationPanel.Kind kind) throws GeneralSecurityException {
            this.kind = kind;
            banner = new Ui.Banner(kind.icon, "", "");
            cards.setOpaque(false);
            for (FileOperationPanel.Mode mode : FileOperationPanel.Mode.values()) {
                FileCrypto engine = new FileCrypto(new KeyManager());
                engine.initialize();
                FileOperationPanel p = new FileOperationPanel(kind, mode, engine);
                panels.put(mode, p);
                cards.add(p, mode.name());
            }
            JPanel body = new JPanel(new BorderLayout(0, 14));
            body.setOpaque(false);
            body.setBorder(BorderFactory.createEmptyBorder(18, 28, 22, 28));
            JPanel toggleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            toggleRow.setOpaque(false);
            toggleRow.add(toggle);
            body.add(toggleRow, BorderLayout.NORTH);
            body.add(cards, BorderLayout.CENTER);
            add(banner, BorderLayout.NORTH);
            add(body, BorderLayout.CENTER);
            toggle.addChangeListener(e -> applyMode());
            applyMode();
        }

        private void applyMode() {
            FileOperationPanel.Mode mode = toggle.getSelectedIndex() == 0
                    ? FileOperationPanel.Mode.ENCRYPT : FileOperationPanel.Mode.DECRYPT;
            ((CardLayout) cards.getLayout()).show(cards, mode.name());
            boolean enc = mode == FileOperationPanel.Mode.ENCRYPT;
            banner.setTexts((enc ? "Encrypt " : "Decrypt ") + kind.title.toLowerCase(), subtitle(enc));
        }

        private String subtitle(boolean enc) {
            return switch (kind) {
                case TEXT -> enc ? "Lock notes and text files behind a password" : "Turn an encrypted text file back into readable text";
                case IMAGE -> enc ? "Protect photos and pictures with AES-256" : "Restore your encrypted images";
                case VIDEO -> enc ? "Encrypt videos of any size without freezing" : "Restore your encrypted videos";
                case FILES -> enc ? "PDF, Word, Excel, PowerPoint and any other file" : "Restore encrypted documents";
                case FOLDER -> enc ? "Lock a whole folder, or several files, as one package" : "Unpack an encrypted folder where you want it";
            };
        }

        FileOperationPanel panel(FileOperationPanel.Mode mode) { return panels.get(mode); }

        void selectMode(FileOperationPanel.Mode mode) {
            toggle.setSelectedIndex(mode == FileOperationPanel.Mode.ENCRYPT ? 0 : 1);
        }
    }

    /** Banner + any content, for the History and Settings pages. */
    private static final class SimplePage extends Page {
        SimplePage(String icon, String title, String subtitle, JComponent content) {
            add(new Ui.Banner(icon, title, subtitle), BorderLayout.NORTH);
            JPanel body = new JPanel(new BorderLayout());
            body.setOpaque(false);
            body.setBorder(BorderFactory.createEmptyBorder(18, 28, 22, 28));
            body.add(content, BorderLayout.CENTER);
            add(body, BorderLayout.CENTER);
        }
    }

    // ------------------------------------------------------------------
    // Sidebar
    // ------------------------------------------------------------------

    private static final class Sidebar extends JPanel {
        private final List<NavButton> buttons = new ArrayList<>();
        private final Logo logo = new Logo();
        private final JLabel themeLabel = new JLabel("Dark mode");
        private final Ui.Switch themeSwitch = new Ui.Switch(Theme.isDark());
        private final JPanel themeRow = new JPanel(new BorderLayout(10, 0));
        boolean compact;

        Sidebar(Map<String, String[]> nav, Consumer<String> onSelect, Runnable onTheme) {
            super(new BorderLayout());
            setOpaque(false);
            add(logo, BorderLayout.NORTH);

            JPanel list = new JPanel();
            list.setOpaque(false);
            list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
            list.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            for (Map.Entry<String, String[]> e : nav.entrySet()) {
                if (e.getKey().equals("HISTORY")) list.add(Box.createVerticalStrut(14));
                NavButton b = new NavButton(e.getKey(), e.getValue()[0], e.getValue()[1]);
                b.addActionListener(ev -> onSelect.accept(b.id));
                buttons.add(b);
                list.add(b);
                list.add(Box.createVerticalStrut(4));
            }
            add(list, BorderLayout.CENTER);

            themeLabel.setForeground(new Color(255, 255, 255, 200));
            themeLabel.setFont(Theme.font(13f, Font.PLAIN));
            themeRow.setOpaque(false);
            themeRow.setBorder(BorderFactory.createEmptyBorder(10, 24, 22, 20));
            themeRow.add(themeLabel, BorderLayout.CENTER);
            themeSwitch.setPreferredSize(new Dimension(44, 24));
            themeSwitch.setToolTipText("Dark mode");
            themeSwitch.addActionListener(e -> { Theme.setDark(themeSwitch.isSelected()); onTheme.run(); });
            themeRow.add(themeSwitch, BorderLayout.EAST);
            add(themeRow, BorderLayout.SOUTH);
            setCompact(false);
        }

        void syncTheme() { themeSwitch.setSelected(Theme.isDark()); }

        void select(String id) {
            for (NavButton b : buttons) b.setSelected(b.id.equals(id));
        }

        void setCompact(boolean c) {
            compact = c;
            for (NavButton b : buttons) b.setCompact(c);
            logo.setCompact(c);
            themeLabel.setVisible(!c);
            themeRow.setBorder(BorderFactory.createEmptyBorder(10, c ? 14 : 24, 22, c ? 14 : 20));
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(compact ? 76 : 232, super.getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setPaint(new GradientPaint(0, 0, Theme.sidebarTop(), 0, getHeight(), Theme.sidebarBottom()));
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.dispose();
        }
    }

    private static final class Logo extends JComponent {
        private boolean compact;

        void setCompact(boolean c) { compact = c; revalidate(); repaint(); }

        @Override public Dimension getPreferredSize() { return new Dimension(100, 84); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Ui.hq(g);
            int size = 40;
            int x = compact ? (getWidth() - size) / 2 : 24, y = 26;
            g2.setPaint(new GradientPaint(x, y, Theme.accent(), x + size, y + size, Theme.accent2()));
            g2.fillRoundRect(x, y, size, size, 14, 14);
            Ui.icon(g2, "shield", x + 8, y + 8, 24, Color.WHITE);
            if (!compact) {
                g2.setColor(Color.WHITE);
                g2.setFont(Theme.font(18f, Font.BOLD));
                g2.drawString("SecureText", x + size + 12, y + 18);
                g2.setColor(new Color(255, 255, 255, 140));
                g2.setFont(Theme.font(11f, Font.PLAIN));
                g2.drawString("File encryption", x + size + 12, y + 34);
            }
            g2.dispose();
        }
    }

    private static final class NavButton extends JComponent {
        final String id;
        private final String title;
        private final String icon;
        private boolean selected, hover, compact;
        private final List<ActionListener> listeners = new ArrayList<>();

        NavButton(String id, String title, String icon) {
            this.id = id;
            this.title = title;
            this.icon = icon;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                @Override public void mouseClicked(MouseEvent e) {
                    ActionEvent ev = new ActionEvent(NavButton.this, ActionEvent.ACTION_PERFORMED, id);
                    for (ActionListener l : listeners) l.actionPerformed(ev);
                }
            });
        }

        void addActionListener(ActionListener l) { listeners.add(l); }
        void setSelected(boolean s) { selected = s; repaint(); }

        void setCompact(boolean c) {
            compact = c;
            setToolTipText(c ? title : null);
            revalidate();
            repaint();
        }

        @Override public Dimension getPreferredSize() { return new Dimension(compact ? 52 : 208, 46); }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, 46); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Ui.hq(g);
            int w = getWidth(), h = getHeight();
            if (selected) {
                g2.setPaint(new GradientPaint(0, 0, Theme.accent(), w, h, Theme.accent2()));
                g2.fillRoundRect(0, 0, w, h, 14, 14);
            } else if (hover) {
                g2.setColor(new Color(255, 255, 255, 22));
                g2.fillRoundRect(0, 0, w, h, 14, 14);
            }
            Color fg = selected ? Color.WHITE : new Color(255, 255, 255, 185);
            int iconSize = 20;
            int ix = compact ? (w - iconSize) / 2 : 16;
            Ui.icon(g2, icon, ix, (h - iconSize) / 2.0, iconSize, fg);
            if (!compact) {
                g2.setColor(fg);
                g2.setFont(Theme.font(14f, selected ? Font.BOLD : Font.PLAIN));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(title, ix + iconSize + 14, (h - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }
    }
}
