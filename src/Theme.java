import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.prefs.Preferences;

/**
 * Theme - the colour palette (light and dark), fonts, and the Swing look-and-feel setup.
 *
 * Custom-painted components (see {@link Ui}) read these colours every time they paint, so
 * switching theme only needs a repaint. Standard Swing components (text fields, scroll bars,
 * file chooser...) are re-themed through a custom Metal colour theme.
 */
public final class Theme {

    private static final Preferences PREFS = Preferences.userRoot().node("securetext");
    private static boolean dark = PREFS.getBoolean("dark", false);
    private static String family;

    private Theme() { }

    public static boolean isDark() { return dark; }

    // ---- palette ----
    static Color bg()         { return dark ? new Color(0x0F1220) : new Color(0xF3F5FB); }
    static Color card()       { return dark ? new Color(0x181C2F) : Color.WHITE; }
    static Color field()      { return dark ? new Color(0x10142A) : new Color(0xF6F7FD); }
    static Color text()       { return dark ? new Color(0xECEEFF) : new Color(0x1B1F3B); }
    static Color muted()      { return dark ? new Color(0x9096BC) : new Color(0x6B7194); }
    static Color border()     { return dark ? new Color(0x2A3050) : new Color(0xE1E4F2); }
    static Color accent()     { return dark ? new Color(0x7C83FF) : new Color(0x5B5BD6); }
    static Color accent2()    { return dark ? new Color(0xB07CFF) : new Color(0x8E54E9); }
    static Color accentSoft() { return dark ? new Color(0x262B52) : new Color(0xEAEAFF); }
    static Color ok()         { return dark ? new Color(0x4CD08A) : new Color(0x1E8E4E); }
    static Color err()        { return dark ? new Color(0xFF7B7B) : new Color(0xC62828); }
    static Color warn()       { return dark ? new Color(0xFFC857) : new Color(0xB26A00); }
    static Color sidebarTop() { return dark ? new Color(0x0B0E1D) : new Color(0x1E2150); }
    static Color sidebarBottom() { return dark ? new Color(0x090B17) : new Color(0x14163A); }

    // ---- fonts ----
    static Font font(float size, int style) {
        if (family == null) {
            Set<String> available = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            family = Font.SANS_SERIF;
            for (String f : new String[] {"Segoe UI", "SF Pro Text", "Helvetica Neue", "Inter", "Roboto", "Noto Sans", "DejaVu Sans", "Arial"}) {
                if (available.contains(f)) { family = f; break; }
            }
        }
        return new Font(family, style, 1).deriveFont(style, size);
    }

    // ---- switching ----

    /** Install the look and feel for the current mode (call once at startup). */
    public static void install() {
        try {
            MetalLookAndFeel.setCurrentTheme(new AppMetalTheme());
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (Exception ignored) {
            // keep whatever look and feel is active
        }
        UIManager.put("Label.foreground", text());
        UIManager.put("Label.font", font(13f, Font.PLAIN));
        UIManager.put("Panel.background", bg());
        UIManager.put("OptionPane.background", card());
        UIManager.put("OptionPane.messageForeground", text());
        UIManager.put("Table.background", card());
        UIManager.put("Table.foreground", text());
        UIManager.put("Table.gridColor", border());
        UIManager.put("Table.selectionBackground", accentSoft());
        UIManager.put("Table.selectionForeground", text());
        UIManager.put("TableHeader.background", card());
        UIManager.put("TableHeader.foreground", muted());
        UIManager.put("ToolTip.background", card());
        UIManager.put("ToolTip.foreground", text());
        UIManager.put("CheckBox.foreground", text());
        UIManager.put("CheckBox.background", card());
        UIManager.put("ScrollPane.background", card());
        UIManager.put("Viewport.background", card());
        UIManager.put("ScrollBar.width", 12);
    }

    /** Switch between light and dark and refresh every open window. */
    public static void setDark(boolean value) {
        if (dark == value) return;
        dark = value;
        PREFS.putBoolean("dark", value);
        install();
        for (Window w : Window.getWindows()) {
            SwingUtilities.updateComponentTreeUI(w);
            w.repaint();
        }
    }

    /** Metal colour theme driven by the current palette. */
    private static final class AppMetalTheme extends DefaultMetalTheme {
        @Override public String getName() { return "SecureText"; }
        @Override protected ColorUIResource getPrimary1() { return new ColorUIResource(border()); }
        @Override protected ColorUIResource getPrimary2() { return new ColorUIResource(accentSoft()); }
        @Override protected ColorUIResource getPrimary3() { return new ColorUIResource(accentSoft()); }
        @Override protected ColorUIResource getSecondary1() { return new ColorUIResource(border()); }
        @Override protected ColorUIResource getSecondary2() { return new ColorUIResource(dark ? new Color(0x20253F) : new Color(0xDADDEC)); }
        @Override protected ColorUIResource getSecondary3() { return new ColorUIResource(bg()); }
        @Override protected ColorUIResource getBlack() { return new ColorUIResource(text()); }
        @Override protected ColorUIResource getWhite() { return new ColorUIResource(card()); }
        @Override public FontUIResource getControlTextFont() { return new FontUIResource(font(13f, Font.PLAIN)); }
        @Override public FontUIResource getSystemTextFont() { return new FontUIResource(font(13f, Font.PLAIN)); }
        @Override public FontUIResource getUserTextFont() { return new FontUIResource(font(13f, Font.PLAIN)); }
        @Override public FontUIResource getMenuTextFont() { return new FontUIResource(font(13f, Font.PLAIN)); }
        @Override public FontUIResource getWindowTitleFont() { return new FontUIResource(font(13f, Font.BOLD)); }
        @Override public FontUIResource getSubTextFont() { return new FontUIResource(font(11f, Font.PLAIN)); }
    }
}
