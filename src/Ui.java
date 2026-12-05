import javax.swing.*;
import javax.swing.event.ChangeListener;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Ui - the small kit of custom-painted widgets that gives SecureText its look:
 * gradient banner, rounded cards, pill buttons, segmented toggle, animated progress bar,
 * password strength meter, drop zone, switch and vector icons. Everything reads colours from
 * {@link Theme} at paint time, so dark mode switches instantly.
 */
final class Ui {

    private Ui() { }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    static Color alpha(Color c, int a) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), a); }

    static Color mix(Color a, Color b, float t) {
        return new Color(
                Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    static Graphics2D hq(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g2;
    }

    static GradientPaint accentGradient(int w, int h) {
        return new GradientPaint(0, 0, Theme.accent(), w, h, Theme.accent2());
    }

    /** Label with a role, so colours and fonts follow the theme. */
    enum Role { TEXT, MUTED, SMALL, HEADING, SECTION }

    static JLabel label(String text, Role role) {
        return new Label(text, role);
    }

    private static class Label extends JLabel {
        private final Role role;

        Label(String text, Role role) {
            super(text);
            this.role = role;
            style();
        }

        private void style() {
            if (role == null) return;
            switch (role) {
                case TEXT -> { setFont(Theme.font(13f, Font.PLAIN)); setForeground(Theme.text()); }
                case MUTED -> { setFont(Theme.font(13f, Font.PLAIN)); setForeground(Theme.muted()); }
                case SMALL -> { setFont(Theme.font(12f, Font.PLAIN)); setForeground(Theme.muted()); }
                case HEADING -> { setFont(Theme.font(18f, Font.BOLD)); setForeground(Theme.text()); }
                case SECTION -> { setFont(Theme.font(12f, Font.BOLD)); setForeground(Theme.muted()); }
            }
        }

        @Override
        public void updateUI() {
            super.updateUI();
            style();
        }

        /** Lets long text shrink (ellipsis) instead of forcing the layout wider. */
        @Override
        public Dimension getMinimumSize() { return new Dimension(10, super.getMinimumSize().height); }
    }

    static JScrollPane scroll(Component view) {
        JScrollPane sp = new JScrollPane(view, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setVerticalScrollBar(new SlimBar());
        sp.setBorder(BorderFactory.createEmptyBorder());   // non-null so a theme switch cannot bring back the default border
        sp.setViewportBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(18);
        return sp;
    }

    /** Thin rounded scroll bar without arrow buttons. */
    static class SlimBar extends JScrollBar {
        SlimBar() { super(JScrollBar.VERTICAL); setOpaque(false); }

        @Override
        public void updateUI() {
            setUI(new SlimBarUI());
            setOpaque(false);
        }

        @Override
        public Dimension getPreferredSize() { return new Dimension(10, 40); }
    }

    private static class SlimBarUI extends javax.swing.plaf.basic.BasicScrollBarUI {
        private boolean hover;

        @Override
        protected void installListeners() {
            super.installListeners();
            scrollbar.addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; scrollbar.repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; scrollbar.repaint(); }
            });
        }

        private JButton zero() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        @Override protected JButton createDecreaseButton(int orientation) { return zero(); }
        @Override protected JButton createIncreaseButton(int orientation) { return zero(); }
        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) { }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g2 = hq(g);
            boolean active = hover || isDragging;
            g2.setColor(alpha(Theme.muted(), active ? 190 : 110));
            g2.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, r.width - 4, r.width - 4);
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Check box
    // ------------------------------------------------------------------

    static class Check extends JCheckBox {
        Check(String text) {
            super(text);
            style();
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        private void style() {
            setOpaque(false);
            setFocusPainted(false);
            setFont(Theme.font(13f, Font.PLAIN));
            setForeground(Theme.text());
        }

        @Override
        public void updateUI() {
            super.updateUI();
            style();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            return new Dimension(26 + fm.stringWidth(getText()) + 4, 24);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            boolean on = isEnabled();
            int box = 18, y = (getHeight() - box) / 2;
            if (isSelected()) {
                g2.setPaint(new GradientPaint(0, y, on ? Theme.accent() : Theme.border(), box, y + box, on ? Theme.accent2() : Theme.border()));
                g2.fillRoundRect(0, y, box, box, 6, 6);
                icon(g2, "check", 2.5, y + 2.5, 13, Color.WHITE);
            } else {
                g2.setColor(Theme.field());
                g2.fillRoundRect(0, y, box, box, 6, 6);
                g2.setColor(on ? Theme.muted() : Theme.border());
                g2.setStroke(new BasicStroke(1.4f));
                g2.drawRoundRect(0, y, box - 1, box - 1, 6, 6);
            }
            g2.setFont(getFont());
            g2.setColor(on ? Theme.text() : Theme.muted());
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(getText(), 26, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // icons
    // ------------------------------------------------------------------

    /** Draw a 24x24-grid line icon scaled to {@code size} at (x, y). */
    static void icon(Graphics2D g0, String name, double x, double y, double size, Color color) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.translate(x, y);
        g.scale(size / 24.0, size / 24.0);
        g.setColor(color);
        g.setStroke(new BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (name) {
            case "lock" -> {
                g.draw(new RoundRectangle2D.Double(5, 11, 14, 10, 3, 3));
                g.draw(new Arc2D.Double(8, 3, 8, 10, 0, 180, Arc2D.OPEN));
                g.fill(new Ellipse2D.Double(11, 14.5, 2, 2));
            }
            case "unlock" -> {
                g.draw(new RoundRectangle2D.Double(5, 11, 14, 10, 3, 3));
                g.draw(new Arc2D.Double(8, 3, 8, 10, 0, 180, Arc2D.OPEN));
                g.draw(new Line2D.Double(16, 8, 16, 11));
            }
            case "shield" -> {
                Path2D p = new Path2D.Double();
                p.moveTo(12, 2.5); p.lineTo(20, 5.5); p.lineTo(20, 12);
                p.quadTo(20, 18.5, 12, 21.5); p.quadTo(4, 18.5, 4, 12); p.lineTo(4, 5.5); p.closePath();
                g.draw(p);
                Path2D c = new Path2D.Double();
                c.moveTo(8.5, 12); c.lineTo(11, 14.5); c.lineTo(15.5, 9.5);
                g.draw(c);
            }
            case "text" -> {
                g.draw(page());
                g.draw(new Line2D.Double(9, 9, 12, 9));
                g.draw(new Line2D.Double(9, 13, 16, 13));
                g.draw(new Line2D.Double(9, 17, 16, 17));
            }
            case "file" -> {
                g.draw(page());
                Path2D fold = new Path2D.Double();
                fold.moveTo(14, 3); fold.lineTo(14, 8); fold.lineTo(19, 8);
                g.draw(fold);
            }
            case "image" -> {
                g.draw(new RoundRectangle2D.Double(3, 4, 18, 16, 3, 3));
                g.fill(new Ellipse2D.Double(7, 8, 3.4, 3.4));
                Path2D m = new Path2D.Double();
                m.moveTo(4, 18); m.lineTo(10, 12.5); m.lineTo(14, 16); m.lineTo(17, 13); m.lineTo(21, 17);
                g.draw(m);
            }
            case "video" -> {
                g.draw(new RoundRectangle2D.Double(3, 5, 18, 14, 3, 3));
                Path2D t = new Path2D.Double();
                t.moveTo(10, 9); t.lineTo(10, 15); t.lineTo(15.5, 12); t.closePath();
                g.fill(t);
            }
            case "folder" -> {
                Path2D p = new Path2D.Double();
                p.moveTo(3, 7); p.lineTo(9.5, 7); p.lineTo(11.5, 9.5); p.lineTo(21, 9.5);
                p.lineTo(21, 19); p.lineTo(3, 19); p.closePath();
                g.draw(p);
            }
            case "clock" -> {
                g.draw(new Ellipse2D.Double(3, 3, 18, 18));
                Path2D h = new Path2D.Double();
                h.moveTo(12, 7); h.lineTo(12, 12); h.lineTo(15.5, 14);
                g.draw(h);
            }
            case "gear" -> {
                g.draw(new Ellipse2D.Double(8.5, 8.5, 7, 7));
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    g.draw(new Line2D.Double(12 + Math.cos(a) * 6.5, 12 + Math.sin(a) * 6.5,
                            12 + Math.cos(a) * 9.5, 12 + Math.sin(a) * 9.5));
                }
                g.draw(new Ellipse2D.Double(5.5, 5.5, 13, 13));
            }
            case "upload" -> {
                g.draw(new Line2D.Double(12, 16, 12, 5));
                Path2D a = new Path2D.Double();
                a.moveTo(7, 9.5); a.lineTo(12, 4.5); a.lineTo(17, 9.5);
                g.draw(a);
                Path2D tray = new Path2D.Double();
                tray.moveTo(4, 15); tray.lineTo(4, 20); tray.lineTo(20, 20); tray.lineTo(20, 15);
                g.draw(tray);
            }
            case "download" -> {
                g.draw(new Line2D.Double(12, 4, 12, 15));
                Path2D a = new Path2D.Double();
                a.moveTo(7, 10.5); a.lineTo(12, 15.5); a.lineTo(17, 10.5);
                g.draw(a);
                Path2D tray = new Path2D.Double();
                tray.moveTo(4, 15); tray.lineTo(4, 20); tray.lineTo(20, 20); tray.lineTo(20, 15);
                g.draw(tray);
            }
            case "key" -> {
                g.draw(new Ellipse2D.Double(3.5, 10.5, 8, 8));
                g.draw(new Line2D.Double(10.5, 11.5, 20, 2.5));
                g.draw(new Line2D.Double(16, 6.5, 18.5, 9));
            }
            case "moon" -> {
                Area moon = new Area(new Ellipse2D.Double(4, 3, 17, 18));
                moon.subtract(new Area(new Ellipse2D.Double(9, 1, 16, 16)));
                g.fill(moon);
            }
            case "sun" -> {
                g.draw(new Ellipse2D.Double(8, 8, 8, 8));
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    g.draw(new Line2D.Double(12 + Math.cos(a) * 7, 12 + Math.sin(a) * 7,
                            12 + Math.cos(a) * 10, 12 + Math.sin(a) * 10));
                }
            }
            case "check" -> {
                Path2D c = new Path2D.Double();
                c.moveTo(5, 12.5); c.lineTo(10, 17.5); c.lineTo(19, 7);
                g.draw(c);
            }
            case "x" -> {
                g.draw(new Line2D.Double(6, 6, 18, 18));
                g.draw(new Line2D.Double(18, 6, 6, 18));
            }
            case "open" -> {
                Path2D box = new Path2D.Double();
                box.moveTo(11, 5); box.lineTo(5, 5); box.lineTo(5, 19); box.lineTo(19, 19); box.lineTo(19, 13);
                g.draw(box);
                g.draw(new Line2D.Double(10, 14, 20, 4));
                Path2D head = new Path2D.Double();
                head.moveTo(14, 4); head.lineTo(20, 4); head.lineTo(20, 10);
                g.draw(head);
            }
            case "trash" -> {
                g.draw(new Line2D.Double(4, 7, 20, 7));
                Path2D bin = new Path2D.Double();
                bin.moveTo(6, 7); bin.lineTo(7, 20); bin.lineTo(17, 20); bin.lineTo(18, 7);
                g.draw(bin);
                g.draw(new Line2D.Double(9.5, 7, 9.5, 4)); g.draw(new Line2D.Double(14.5, 7, 14.5, 4));
                g.draw(new Line2D.Double(9.5, 4, 14.5, 4));
            }
            case "plus" -> {
                g.draw(new Line2D.Double(12, 5, 12, 19));
                g.draw(new Line2D.Double(5, 12, 19, 12));
            }
            default -> g.draw(new Ellipse2D.Double(4, 4, 16, 16));
        }
        g.dispose();
    }

    private static Path2D page() {
        Path2D p = new Path2D.Double();
        p.moveTo(6, 3); p.lineTo(14, 3); p.lineTo(19, 8); p.lineTo(19, 21); p.lineTo(6, 21); p.closePath();
        return p;
    }

    // ------------------------------------------------------------------
    // Card
    // ------------------------------------------------------------------

    /** Rounded surface with a soft shadow. */
    static class Card extends JPanel {
        Card(LayoutManager lm) {
            super(lm);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(18, 18, 20, 18));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth() - 4, h = getHeight() - 5;
            if (!Theme.isDark()) {
                for (int i = 4; i >= 1; i--) {
                    g2.setColor(new Color(40, 50, 120, 6));
                    g2.fillRoundRect(2 - i + 1, 2 - i + 3, w + 2 * i - 2, h + 2 * i - 2, 22 + i, 22 + i);
                }
            }
            g2.setColor(Theme.card());
            g2.fillRoundRect(2, 2, w, h, 20, 20);
            g2.setColor(Theme.border());
            g2.drawRoundRect(2, 2, w, h, 20, 20);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    // ------------------------------------------------------------------
    // Button
    // ------------------------------------------------------------------

    enum Kind { PRIMARY, SECONDARY, GHOST, DANGER }

    static class Button extends JButton {
        private final Kind kind;
        private final String iconName;
        private boolean hover, pressed;

        Button(String text, String icon, Kind kind) {
            super(text);
            this.kind = kind;
            this.iconName = icon;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(Theme.font(13f, Font.BOLD));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; pressed = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) { pressed = true; repaint(); }
                @Override public void mouseReleased(MouseEvent e) { pressed = false; repaint(); }
            });
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { repaint(); }
                @Override public void focusLost(FocusEvent e) { repaint(); }
            });
        }

        @Override
        public void updateUI() {
            super.updateUI();
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setFont(Theme.font(13f, Font.BOLD));
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int w = 28 + fm.stringWidth(getText() == null ? "" : getText());
            if (iconName != null) w += 26;
            return new Dimension(w, 40);
        }

        @Override
        public Dimension getMinimumSize() { return new Dimension(40, 40); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            boolean on = isEnabled();
            Color fg;
            switch (kind) {
                case PRIMARY -> {
                    if (on) {
                        Color a = Theme.accent(), b = Theme.accent2();
                        if (pressed) { a = a.darker(); b = b.darker(); }
                        else if (hover) { a = mix(a, Color.WHITE, 0.12f); b = mix(b, Color.WHITE, 0.12f); }
                        g2.setPaint(new GradientPaint(0, 0, a, w, h, b));
                        fg = Color.WHITE;
                    } else {
                        g2.setPaint(Theme.border());
                        fg = Theme.muted();
                    }
                    g2.fillRoundRect(0, 0, w, h, 14, 14);
                }
                case SECONDARY -> {
                    g2.setColor(on ? (hover || pressed ? mix(Theme.accentSoft(), Theme.accent(), 0.18f) : Theme.accentSoft()) : alpha(Theme.border(), 120));
                    g2.fillRoundRect(0, 0, w, h, 14, 14);
                    fg = on ? Theme.accent() : Theme.muted();
                }
                case DANGER -> {
                    g2.setColor(alpha(Theme.err(), on ? (hover || pressed ? 44 : 26) : 10));
                    g2.fillRoundRect(0, 0, w, h, 14, 14);
                    fg = on ? Theme.err() : Theme.muted();
                }
                default -> {
                    if (on && (hover || pressed)) {
                        g2.setColor(Theme.accentSoft());
                        g2.fillRoundRect(0, 0, w, h, 14, 14);
                    }
                    fg = on ? Theme.text() : Theme.muted();
                }
            }
            if (isFocusOwner() && on) {
                g2.setColor(alpha(Theme.accent(), 140));
                g2.setStroke(new BasicStroke(2f));
                g2.drawRoundRect(1, 1, w - 3, h - 3, 14, 14);
            }
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            String text = getText() == null ? "" : getText();
            int iconSize = 16;
            int contentW = fm.stringWidth(text) + (iconName != null ? iconSize + (text.isEmpty() ? 0 : 8) : 0);
            int x = (w - contentW) / 2;
            if (iconName != null) {
                icon(g2, iconName, x, (h - iconSize) / 2.0, iconSize, fg);
                x += iconSize + (text.isEmpty() ? 0 : 8);
            }
            g2.setColor(fg);
            g2.drawString(text, x, (h - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Banner
    // ------------------------------------------------------------------

    /** Gradient page header with an icon, title and subtitle. */
    static class Banner extends JComponent {
        private final String icon;
        private String title;
        private String subtitle;

        Banner(String icon, String title, String subtitle) {
            this.icon = icon;
            this.title = title;
            this.subtitle = subtitle;
            setPreferredSize(new Dimension(100, 104));
            setMinimumSize(new Dimension(100, 104));
        }

        void setTexts(String title, String subtitle) {
            this.title = title;
            this.subtitle = subtitle;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            Shape clip = new RoundRectangle2D.Double(0, 0, w, h, 0, 0);
            g2.setClip(clip);
            g2.setPaint(accentGradient(w, h));
            g2.fillRect(0, 0, w, h);
            g2.setColor(new Color(255, 255, 255, 22));
            g2.fill(new Ellipse2D.Double(w - 190, -90, 260, 260));
            g2.setColor(new Color(255, 255, 255, 16));
            g2.fill(new Ellipse2D.Double(w - 330, 30, 190, 190));
            g2.setColor(new Color(255, 255, 255, 12));
            g2.fill(new Ellipse2D.Double(-50, h - 50, 120, 120));
            g2.setClip(null);

            int pad = 32, badge = 52;
            g2.setColor(new Color(255, 255, 255, 40));
            g2.fill(new RoundRectangle2D.Double(pad, (h - badge) / 2.0, badge, badge, 18, 18));
            icon(g2, icon, pad + (badge - 28) / 2.0, (h - 28) / 2.0, 28, Color.WHITE);

            int tx = pad + badge + 18;
            g2.setColor(Color.WHITE);
            g2.setFont(Theme.font(23f, Font.BOLD));
            FontMetrics f1 = g2.getFontMetrics();
            int blockH = f1.getHeight() + 18;
            int y = (h - blockH) / 2 + f1.getAscent() - 2;
            g2.drawString(title, tx, y);
            g2.setColor(new Color(255, 255, 255, 215));
            g2.setFont(Theme.font(13f, Font.PLAIN));
            g2.drawString(subtitle, tx, y + 24);
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Segmented control
    // ------------------------------------------------------------------

    static class Segmented extends JComponent {
        private final String[] labels;
        private final String[] icons;
        private int selected;
        private int hover = -1;
        private final List<ChangeListener> listeners = new ArrayList<>();

        Segmented(String[] labels, String[] icons) {
            this.labels = labels;
            this.icons = icons;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    int i = indexAt(e.getX());
                    if (i >= 0) setSelectedIndex(i);
                }
                @Override public void mouseExited(MouseEvent e) { hover = -1; repaint(); }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) { hover = indexAt(e.getX()); repaint(); }
            });
        }

        void addChangeListener(ChangeListener l) { listeners.add(l); }

        int getSelectedIndex() { return selected; }

        void setSelectedIndex(int i) {
            if (i == selected) return;
            selected = i;
            repaint();
            javax.swing.event.ChangeEvent ev = new javax.swing.event.ChangeEvent(this);
            for (ChangeListener l : listeners) l.stateChanged(ev);
        }

        private int segmentWidth() { return 150; }

        private int indexAt(int x) {
            int i = (x - 4) / segmentWidth();
            return i >= 0 && i < labels.length ? i : -1;
        }

        @Override
        public Dimension getPreferredSize() { return new Dimension(labels.length * segmentWidth() + 8, 44); }

        @Override
        public Dimension getMaximumSize() { return getPreferredSize(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            g2.setColor(Theme.isDark() ? Theme.card() : new Color(0xE6E9F6));
            g2.fillRoundRect(0, 0, w - 1, h - 1, h, h);
            int sw = segmentWidth();
            for (int i = 0; i < labels.length; i++) {
                int x = 4 + i * sw;
                boolean sel = i == selected;
                if (sel) {
                    g2.setPaint(new GradientPaint(x, 0, Theme.accent(), x + sw, h, Theme.accent2()));
                    g2.fillRoundRect(x, 4, sw, h - 9, h - 9, h - 9);
                } else if (i == hover) {
                    g2.setColor(alpha(Theme.accent(), 28));
                    g2.fillRoundRect(x, 4, sw, h - 9, h - 9, h - 9);
                }
                Color fg = sel ? Color.WHITE : Theme.muted();
                g2.setFont(Theme.font(13f, Font.BOLD));
                FontMetrics fm = g2.getFontMetrics();
                int iconSize = 16;
                int cw = fm.stringWidth(labels[i]) + iconSize + 8;
                int cx = x + (sw - cw) / 2;
                icon(g2, icons[i], cx, (h - iconSize) / 2.0, iconSize, fg);
                g2.setColor(fg);
                g2.drawString(labels[i], cx + iconSize + 8, (h - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Progress bar
    // ------------------------------------------------------------------

    static class Progress extends JComponent {
        private int value;
        private boolean indeterminate;
        private double phase;
        private final Timer timer = new Timer(28, e -> { phase = (phase + 0.018) % 1.0; repaint(); });

        Progress() { setPreferredSize(new Dimension(100, 10)); setMinimumSize(new Dimension(20, 10)); }

        void setValue(int v) { value = Math.max(0, Math.min(100, v)); repaint(); }

        int getValue() { return value; }

        void setIndeterminate(boolean on) {
            indeterminate = on;
            if (on && isDisplayable()) timer.start(); else timer.stop();
            repaint();
        }

        boolean isIndeterminate() { return indeterminate; }

        @Override public void addNotify() { super.addNotify(); if (indeterminate) timer.start(); }
        @Override public void removeNotify() { timer.stop(); super.removeNotify(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            g2.setColor(Theme.isDark() ? new Color(0x262B4A) : new Color(0xE3E6F5));
            g2.fillRoundRect(0, 0, w, h, h, h);
            int fillW;
            int x = 0;
            if (indeterminate) {
                fillW = Math.max(h, w / 3);
                x = (int) ((w + fillW) * phase) - fillW;
            } else {
                fillW = value <= 0 ? 0 : Math.max(h, (int) (w * (value / 100.0)));
            }
            if (fillW > 0) {
                Shape oldClip = g2.getClip();
                g2.clip(new RoundRectangle2D.Double(0, 0, w, h, h, h));
                g2.setPaint(new GradientPaint(0, 0, Theme.accent(), w, 0, Theme.accent2()));
                g2.fillRoundRect(x, 0, fillW, h, h, h);
                g2.setClip(oldClip);
            }
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Strength meter
    // ------------------------------------------------------------------

    static class Meter extends JComponent {
        private int level;
        private Color color = Color.GRAY;

        Meter() { setPreferredSize(new Dimension(100, 8)); setMinimumSize(new Dimension(20, 8)); }

        void setLevel(int level, Color color) {
            this.level = level;
            this.color = color;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int gap = 5, segs = 4;
            int w = (getWidth() - gap * (segs - 1)) / segs;
            for (int i = 0; i < segs; i++) {
                g2.setColor(i < level ? color : Theme.border());
                g2.fillRoundRect(i * (w + gap), 0, w, getHeight(), getHeight(), getHeight());
            }
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------
    // Password field
    // ------------------------------------------------------------------

    static class Field extends JPasswordField {
        private boolean focused;

        Field() {
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(9, 13, 9, 13));
            style();
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { focused = true; repaint(); }
                @Override public void focusLost(FocusEvent e) { focused = false; repaint(); }
            });
        }

        private void style() {
            setForeground(Theme.text());
            setCaretColor(Theme.text());
            setSelectionColor(alpha(Theme.accent(), 90));
            setSelectedTextColor(Theme.text());
            setFont(Theme.font(14f, Font.PLAIN));
        }

        @Override
        public void updateUI() {
            super.updateUI();
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(9, 13, 9, 13));
            style();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            g2.setColor(isEnabled() ? Theme.field() : alpha(Theme.border(), 90));
            g2.fillRoundRect(0, 0, w - 1, h - 1, 14, 14);
            g2.setColor(focused ? Theme.accent() : Theme.border());
            g2.setStroke(new BasicStroke(focused ? 2f : 1f));
            g2.drawRoundRect(focused ? 1 : 0, focused ? 1 : 0, w - (focused ? 3 : 1), h - (focused ? 3 : 1), 14, 14);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    // ------------------------------------------------------------------
    // Drop zone
    // ------------------------------------------------------------------

    static class DropZone extends JComponent {
        private String title = "";
        private String subtitle = "";
        private String hint = "";
        private boolean hot;
        private boolean filled;
        private String fileLabel = "";

        DropZone() {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(200, 134));
            setMinimumSize(new Dimension(100, 120));
        }

        void setTexts(String title, String subtitle, String hint) {
            this.title = title;
            this.subtitle = subtitle;
            this.hint = hint;
            repaint();
        }

        /** Show the chosen file instead of the instructions. */
        void setChosen(String label) {
            filled = label != null && !label.isEmpty();
            fileLabel = label == null ? "" : label;
            repaint();
        }

        void setHot(boolean hot) {
            if (this.hot != hot) { this.hot = hot; repaint(); }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            boolean on = isEnabled();
            Color accent = Theme.accent();
            g2.setColor(alpha(accent, hot ? 46 : (on ? 16 : 6)));
            g2.fillRoundRect(1, 1, w - 3, h - 3, 20, 20);
            g2.setColor(alpha(accent, hot ? 255 : (on ? 150 : 70)));
            g2.setStroke(new BasicStroke(hot ? 2.2f : 1.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {7f, 6f}, 0f));
            g2.drawRoundRect(1, 1, w - 3, h - 3, 20, 20);

            int badge = 46;
            int bx = (w - badge) / 2, by = Math.max(10, h / 2 - 54);
            g2.setPaint(new GradientPaint(bx, by, Theme.accent(), bx + badge, by + badge, Theme.accent2()));
            g2.fill(new Ellipse2D.Double(bx, by, badge, badge));
            icon(g2, filled ? "check" : "upload", bx + 11, by + 11, 24, Color.WHITE);

            int ty = by + badge + 22;
            g2.setFont(Theme.font(14f, Font.BOLD));
            g2.setColor(Theme.text());
            drawCentered(g2, filled ? fileLabel : title, w, ty);
            g2.setFont(Theme.font(12f, Font.PLAIN));
            g2.setColor(Theme.muted());
            drawCentered(g2, filled ? "Click or drop to choose a different one" : subtitle, w, ty + 19);
            if (!filled && !hint.isEmpty()) {
                g2.setFont(Theme.font(11f, Font.PLAIN));
                g2.setColor(alpha(Theme.muted(), 190));
                drawCentered(g2, hint, w, ty + 36);
            }
            g2.dispose();
        }

        /** Draw text centered, shortening with "..." if it is too wide. */
        private static void drawCentered(Graphics2D g2, String text, int w, int baseline) {
            FontMetrics fm = g2.getFontMetrics();
            int max = w - 28;
            String t = text;
            while (fm.stringWidth(t) > max && t.length() > 4) {
                t = t.substring(0, t.length() - 4) + "...";
            }
            g2.drawString(t, (w - fm.stringWidth(t)) / 2, baseline);
        }
    }

    // ------------------------------------------------------------------
    // Switch
    // ------------------------------------------------------------------

    static class Switch extends JComponent {
        private boolean on;
        private boolean onLight;
        private final List<ActionListener> listeners = new ArrayList<>();

        /** Use on a light/themed surface (the default look is made for the dark sidebar). */
        Switch onSurface() { onLight = true; return this; }

        Switch(boolean on) {
            this.on = on;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(42, 24));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { setSelected(!Switch.this.on); fire(); }
            });
        }

        void addActionListener(ActionListener l) { listeners.add(l); }
        boolean isSelected() { return on; }
        void setSelected(boolean v) { on = v; repaint(); }

        private void fire() {
            ActionEvent ev = new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "toggle");
            for (ActionListener l : listeners) l.actionPerformed(ev);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            g2.setColor(on ? Theme.accent() : (onLight ? alpha(Theme.muted(), 120) : new Color(255, 255, 255, 60)));
            g2.fillRoundRect(0, 0, w, h, h, h);
            g2.setColor(Color.WHITE);
            int d = h - 6;
            g2.fillOval(on ? w - d - 3 : 3, 3, d, d);
            g2.dispose();
        }
    }
    // ------------------------------------------------------------------
    // Wrapped text (reports its own height for the current width)
    // ------------------------------------------------------------------

    static class WrappedText extends JComponent {
        private String text = "";
        private Color color;
        private int lastHeight = -1;

        WrappedText() {
            setFont(Theme.font(13f, Font.PLAIN));
            addComponentListener(new java.awt.event.ComponentAdapter() {
                @Override public void componentResized(java.awt.event.ComponentEvent e) {
                    int h = heightFor(getWidth());
                    if (h != lastHeight) { lastHeight = h; revalidate(); }
                }
            });
        }

        void setText(String text, Color color) {
            this.text = text == null ? "" : text;
            this.color = color;
            revalidate();
            repaint();
        }

        String getText() { return text; }

        @Override
        public void updateUI() {
            super.updateUI();
            setFont(Theme.font(13f, Font.PLAIN));
        }

        private int heightFor(int width) {
            FontMetrics fm = getFontMetrics(getFont());
            return Math.max(2, wrap(text, fm, Math.max(60, width)).size()) * fm.getHeight() + 4;
        }

        @Override
        public Dimension getPreferredSize() {
            int w = getWidth() > 0 ? getWidth() : 320;
            return new Dimension(10, heightFor(w));
        }

        @Override
        public Dimension getMinimumSize() { return new Dimension(10, getPreferredSize().height); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            g2.setFont(getFont());
            g2.setColor(color == null ? Theme.text() : color);
            FontMetrics fm = g2.getFontMetrics();
            int y = fm.getAscent() + 1;
            for (String line : wrap(text, fm, getWidth())) {
                g2.drawString(line, 0, y);
                y += fm.getHeight();
            }
            g2.dispose();
        }
    }

    /** Greedy word wrap; '\n' starts a new paragraph. */
    static List<String> wrap(String text, FontMetrics fm, int width) {
        List<String> lines = new ArrayList<>();
        for (String para : text.split("\n", -1)) {
            StringBuilder cur = new StringBuilder();
            for (String word : para.split(" ")) {
                String candidate = cur.length() == 0 ? word : cur + " " + word;
                if (fm.stringWidth(candidate) <= width || cur.length() == 0) {
                    cur = new StringBuilder(candidate);
                } else {
                    lines.add(cur.toString());
                    cur = new StringBuilder(word);
                }
            }
            lines.add(cur.toString());
        }
        return lines;
    }

    // ------------------------------------------------------------------
    // Info view (big icon + title + wrapped body, used by previews and empty states)
    // ------------------------------------------------------------------

    static class InfoView extends JComponent {
        private String icon = "file";
        private String title = "";
        private String body = "";

        void setContent(String icon, String title, String body) {
            this.icon = icon;
            this.title = title;
            this.body = body;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = hq(g);
            int w = getWidth(), h = getHeight();
            int badge = 76;
            Font titleFont = Theme.font(16f, Font.BOLD);
            Font bodyFont = Theme.font(13f, Font.PLAIN);
            int textW = Math.min(w - 48, 340);
            FontMetrics bfm = g2.getFontMetrics(bodyFont);
            List<String> lines = textW > 40 ? wrap(body, bfm, textW) : new ArrayList<>();
            int blockH = badge + 20 + 24 + lines.size() * bfm.getHeight() + 6;
            int y = Math.max(8, (h - blockH) / 2);
            int bx = (w - badge) / 2;
            g2.setColor(alpha(Theme.accent(), 30));
            g2.fill(new Ellipse2D.Double(bx - 8, y - 8, badge + 16, badge + 16));
            g2.setPaint(new GradientPaint(bx, y, Theme.accent(), bx + badge, y + badge, Theme.accent2()));
            g2.fill(new Ellipse2D.Double(bx, y, badge, badge));
            icon(g2, icon, bx + (badge - 36) / 2.0, y + (badge - 36) / 2.0, 36, Color.WHITE);
            y += badge + 20;
            g2.setFont(titleFont);
            g2.setColor(Theme.text());
            FontMetrics tfm = g2.getFontMetrics();
            g2.drawString(title, (w - tfm.stringWidth(title)) / 2, y + tfm.getAscent());
            y += 30;
            g2.setFont(bodyFont);
            g2.setColor(Theme.muted());
            for (String line : lines) {
                g2.drawString(line, (w - bfm.stringWidth(line)) / 2, y + bfm.getAscent());
                y += bfm.getHeight();
            }
            g2.dispose();
        }
    }
}
