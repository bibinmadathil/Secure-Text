import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** SettingsPage - theme switch, key-file generator, data location and a short "how it works". */
public class SettingsPage extends JPanel {

    private final Ui.Switch darkSwitch = new Ui.Switch(Theme.isDark()).onSurface();
    private final JLabel keyStatus = Ui.label(" ", Ui.Role.SMALL);

    public SettingsPage(Runnable onThemeChanged) {
        super(new BorderLayout());
        setOpaque(false);
        JPanel col = new JPanel(new GridBagLayout());
        col.setOpaque(false);
        int y = 0;

        // Appearance
        Ui.Card appearance = new Ui.Card(new BorderLayout(16, 0));
        JPanel t1 = textBlock("Dark mode", "Easier on the eyes at night. Your choice is remembered.");
        appearance.add(t1, BorderLayout.CENTER);
        darkSwitch.setPreferredSize(new Dimension(48, 26));
        darkSwitch.addActionListener(e -> { Theme.setDark(darkSwitch.isSelected()); onThemeChanged.run(); });
        JPanel sw = new JPanel(new GridBagLayout());
        sw.setOpaque(false);
        sw.add(darkSwitch);
        appearance.add(sw, BorderLayout.EAST);
        add(col, appearance, y++);

        // Key files
        Ui.Card keys = new Ui.Card(new BorderLayout(16, 0));
        keys.add(textBlock("Key files", "A key file is a second secret, like a physical key. Use it with a password or instead of one. "
                + "Create one here, store copies somewhere safe, and pick it in any Encrypt / Decrypt tab."), BorderLayout.CENTER);
        JPanel kb = new JPanel(new GridBagLayout());
        kb.setOpaque(false);
        Ui.Button gen = new Ui.Button("Create key file", "key", Ui.Kind.PRIMARY);
        gen.addActionListener(e -> createKeyFile());
        kb.add(gen);
        keys.add(kb, BorderLayout.EAST);
        keys.add(keyStatus, BorderLayout.SOUTH);
        add(col, keys, y++);

        // Data
        Ui.Card data = new Ui.Card(new BorderLayout(16, 0));
        data.add(textBlock("Your data", "History log: " + HistoryLog.get().file()
                + "\nSecureText stores no passwords, keys or file contents. Everything is processed on this computer."), BorderLayout.CENTER);
        add(col, data, y++);

        // How it works
        Ui.Card about = new Ui.Card(new BorderLayout());
        about.add(textBlock("How your files are protected",
                "AES-256-GCM encryption in 1 MB chunks, so even huge videos use little memory. "
                + "The key comes from your password (and optional key file) using PBKDF2-HMAC-SHA256 with 600,000 rounds and a random salt per file. "
                + "Any change, truncation or reordering of an encrypted file is detected. There is no password recovery: keep your passwords and key files safe."),
                BorderLayout.CENTER);
        add(col, about, y++);

        GridBagConstraints filler = new GridBagConstraints();
        filler.gridy = y;
        filler.weighty = 1;
        col.add(Box.createVerticalGlue(), filler);
        add(Ui.scroll(col), BorderLayout.CENTER);
    }

    void syncTheme() { darkSwitch.setSelected(Theme.isDark()); }

    private static void add(JPanel col, JComponent c, int y) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = y;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.NORTHWEST;
        g.insets = new Insets(0, 0, 14, 0);
        col.add(c, g);
    }

    private static JPanel textBlock(String title, String body) {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setOpaque(false);
        JLabel h = Ui.label(title, Ui.Role.TEXT);
        h.setFont(Theme.font(15f, Font.BOLD));
        p.add(h, BorderLayout.NORTH);
        Ui.WrappedText t = new Ui.WrappedText();
        t.setText(body, Theme.muted());
        p.add(t, BorderLayout.CENTER);
        return p;
    }

    private void createKeyFile() {
        JFileChooser fc = new JFileChooser(System.getProperty("user.home"));
        fc.setDialogTitle("Create a new key file");
        fc.setSelectedFile(new java.io.File(fc.getCurrentDirectory(), "my-secret.stxkey"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path target = fc.getSelectedFile().toPath();
        try {
            FileCrypto.generateKeyFile(target);
            keyStatus.setForeground(Theme.ok());
            keyStatus.setText("Created " + target + ". Keep a safe backup copy: it cannot be recovered.");
        } catch (java.nio.file.FileAlreadyExistsException e) {
            keyStatus.setForeground(Theme.err());
            keyStatus.setText("That file already exists. SecureText never overwrites a key file.");
        } catch (IOException e) {
            keyStatus.setForeground(Theme.err());
            keyStatus.setText("Could not create the key file: " + e.getMessage());
        }
    }
}
