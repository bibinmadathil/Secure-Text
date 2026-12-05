import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.List;
import java.util.Arrays;

/** Headless end-to-end test of the real screens: drives the widgets exactly like a user would. */
public class UiSmokeTest {
    static int failed = 0;
    static final String PW = "Str0ng-Passphrase!";
    static SecureTextApp.Content content;
    static Path dir;

    static void onEdt(Runnable r) throws Exception { SwingUtilities.invokeAndWait(r); }

    static void check(boolean ok, String msg) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + msg);
        if (!ok) failed++;
    }

    static boolean busy(FileOperationPanel p) throws Exception {
        boolean[] b = new boolean[1];
        onEdt(() -> b[0] = p.isBusy());
        return b[0];
    }

    static void waitIdle(FileOperationPanel p) throws Exception {
        Thread.sleep(60);
        for (int i = 0; i < 1200 && busy(p); i++) Thread.sleep(50);
        Thread.sleep(200);   // let previews finish
    }

    static String status(FileOperationPanel p) throws Exception {
        String[] s = new String[1];
        onEdt(() -> s[0] = p.statusText());
        return s[0];
    }

    static void run(FileOperationPanel p, List<Path> in, String pw, String confirm, Path key) throws Exception {
        onEdt(() -> { p.setInputs(in); p.enterCredentials(pw, confirm, key); p.pressStart(); });
        waitIdle(p);
    }

    static void save(FileOperationPanel p, Path target) throws Exception {
        onEdt(() -> p.saveTo(target));
        waitIdle(p);
    }

    static Path result(FileOperationPanel p) throws Exception {
        Path[] r = new Path[1];
        onEdt(() -> r[0] = p.resultFile());
        return r[0];
    }

    static void layoutAll(Component c) {
        if (c instanceof Container ct) { ct.doLayout(); for (Component k : ct.getComponents()) layoutAll(k); }
    }

    /** Screenshots are only written when run with -Dshots=<folder>. */
    static void shot(String name, int w, int h) throws Exception {
        String folder = System.getProperty("shots");
        String file = folder == null ? null : folder + "/" + name;
        onEdt(() -> {
            content.setSize(w, h);
            content.updateCompactNow();
            layoutAll(content);
            layoutAll(content);
            layoutAll(content);
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            content.paint(g);
            g.dispose();
            if (file == null) return;     // layout/resize above always runs; the image is only written with -Dshots
            try { ImageIO.write(img, "png", new java.io.File(file)); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    static void page(String id) throws Exception { onEdt(() -> content.showPage(id)); }

    static void mode(FileOperationPanel.Kind k, FileOperationPanel.Mode m) throws Exception {
        onEdt(() -> content.toolPage(k).selectMode(m));
    }

    /** Encrypt -> save -> decrypt -> save, then compare with the original. */
    static void cycle(FileOperationPanel.Kind kind, Path original, String label) throws Exception {
        FileOperationPanel enc = content.panel(kind, FileOperationPanel.Mode.ENCRYPT);
        FileOperationPanel dec = content.panel(kind, FileOperationPanel.Mode.DECRYPT);
        run(enc, List.of(original), PW, PW, null);
        check(result(enc) != null, label + ": encrypt produced a result -> " + status(enc).split("\n")[0]);
        Path saved = dir.resolve(original.getFileName() + ".stxt");
        save(enc, saved);
        check(Files.isRegularFile(saved) && Files.size(saved) > 0, label + ": encrypted file saved");
        boolean[] cleared = new boolean[1];
        onEdt(() -> cleared[0] = enc.passwordCleared());
        check(cleared[0], label + ": password field cleared after success");

        run(dec, List.of(saved), "wrong-password-123", null, null);
        check(result(dec) == null && status(dec).toLowerCase().contains("wrong password"), label + ": wrong password rejected -> " + status(dec).split("\n")[0]);
        run(dec, List.of(saved), PW, null, null);
        check(result(dec) != null, label + ": decrypt produced a result");
        Path out = dir.resolve("out-" + original.getFileName());
        save(dec, out);
        check(Files.exists(out) && Files.mismatch(out, original) == -1, label + ": decrypted file identical to original");
    }

    public static void main(String[] args) throws Exception {
        dir = Files.createTempDirectory("stxt-ui");
        System.setProperty("securetext.home", dir.resolve("home").toString());
        SecureRandom rnd = new SecureRandom();
        Theme.install();

        // ---- sample data ----
        Path txt = dir.resolve("notes.txt");
        Files.writeString(txt, "Meeting notes\n\nSecret plan: ship the encryption tool.\nBudget: 12,000\n".repeat(25));
        BufferedImage img = new BufferedImage(640, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(0xFF8A65), 640, 400, new Color(0x5C6BC0)));
        g.fillRect(0, 0, 640, 400);
        g.setColor(new Color(255, 255, 255, 220));
        g.fillOval(420, 60, 120, 120);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 52));
        g.drawString("Holiday 2026", 40, 340);
        g.dispose();
        Path png = dir.resolve("holiday.png");
        ImageIO.write(img, "png", png.toFile());
        Path mp4 = dir.resolve("clip.mp4");
        byte[] video = new byte[3_300_000]; rnd.nextBytes(video); Files.write(mp4, video);
        Path pdf = dir.resolve("report.pdf");
        byte[] pdfBytes = new byte[250_000]; rnd.nextBytes(pdfBytes);
        System.arraycopy("%PDF-1.7\n".getBytes(), 0, pdfBytes, 0, 9);
        Files.write(pdf, pdfBytes);
        Path docx = dir.resolve("letter.docx"); Files.write(docx, new byte[20_000]);
        Path odd = dir.resolve("data.xyz"); Files.write(odd, "anything goes".getBytes());

        onEdt(() -> { try { content = new SecureTextApp.Content(); } catch (Exception e) { throw new RuntimeException(e); } });
        FileOperationPanel.Kind[] kinds = FileOperationPanel.Kind.values();
        check(kinds.length == 5, "five tool pages: Text, Images, Videos, Files, Folders");

        // ---- every tab, full round trip ----
        cycle(FileOperationPanel.Kind.TEXT, txt, "Text");
        shot("ui-text-decrypted-light.png", 1180, 780);
        cycle(FileOperationPanel.Kind.IMAGE, png, "Image");
        mode(FileOperationPanel.Kind.IMAGE, FileOperationPanel.Mode.DECRYPT);
        page("IMAGE");
        shot("ui-image-decrypted-light.png", 1180, 780);
        cycle(FileOperationPanel.Kind.VIDEO, mp4, "Video");
        cycle(FileOperationPanel.Kind.FILES, pdf, "PDF");
        cycle(FileOperationPanel.Kind.FILES, docx, "Word document");
        cycle(FileOperationPanel.Kind.FILES, odd, "Unknown file type (.xyz)");

        // ---- folder ----
        Path folder = Files.createDirectories(dir.resolve("Project Files"));
        Files.createDirectories(folder.resolve("docs/images")); Files.createDirectories(folder.resolve("empty"));
        Files.write(folder.resolve("readme.txt"), "hello folder".getBytes());
        Files.write(folder.resolve("docs/spec.pdf"), pdfBytes);
        Files.write(folder.resolve("docs/images/pic.bin"), video);
        FileOperationPanel fEnc = content.panel(FileOperationPanel.Kind.FOLDER, FileOperationPanel.Mode.ENCRYPT);
        FileOperationPanel fDec = content.panel(FileOperationPanel.Kind.FOLDER, FileOperationPanel.Mode.DECRYPT);
        run(fEnc, List.of(folder), PW, PW, null);
        check(result(fEnc) != null, "Folder: encrypt produced a result -> " + status(fEnc).split("\n")[0]);
        Path folderEnc = dir.resolve("Project Files.stxt");
        save(fEnc, folderEnc);
        check(Files.isRegularFile(folderEnc), "Folder: encrypted package saved as one file");
        run(fDec, List.of(folderEnc), PW, null, null);
        check(result(fDec) != null, "Folder: decrypt succeeded -> " + status(fDec).split("\n")[0]);
        Path unpackDir = Files.createDirectories(dir.resolve("unpacked"));
        save(fDec, unpackDir);
        Path restored = unpackDir.resolve("Project Files");
        check(Files.isDirectory(restored.resolve("empty")) && "hello folder".equals(Files.readString(restored.resolve("readme.txt")))
                && Files.mismatch(restored.resolve("docs/images/pic.bin"), folder.resolve("docs/images/pic.bin")) == -1,
                "Folder: unpacked tree identical (incl. empty dir)");
        Path[] saved = new Path[1];
        onEdt(() -> saved[0] = fDec.savedPath());
        check(saved[0] != null && saved[0].equals(restored), "Folder: reports where it was unpacked");
        save(fDec, unpackDir);   // unpack again -> must not overwrite
        check(Files.isDirectory(unpackDir.resolve("Project Files (2)")), "Folder: second unpack goes to 'Project Files (2)'");

        // several loose files as one bundle
        run(fEnc, List.of(txt, pdf), PW, PW, null);
        check(result(fEnc) != null, "Folder tab: several files encrypted as one bundle");

        // ---- key file ----
        Path key = dir.resolve("my.stxkey"); FileCrypto.generateKeyFile(key);
        FileOperationPanel tEnc = content.panel(FileOperationPanel.Kind.TEXT, FileOperationPanel.Mode.ENCRYPT);
        FileOperationPanel tDec = content.panel(FileOperationPanel.Kind.TEXT, FileOperationPanel.Mode.DECRYPT);
        run(tEnc, List.of(txt), "", "", key);
        check(result(tEnc) != null, "Key file only (no password): encrypt works -> " + status(tEnc).split("\n")[0]);
        Path kEnc = dir.resolve("keyed.stxt"); save(tEnc, kEnc);
        run(tDec, List.of(kEnc), "", null, null);
        check(result(tDec) == null && status(tDec).contains("key file"), "Decrypt without the key file is refused -> " + status(tDec).split("\n")[0]);
        run(tDec, List.of(kEnc), "", null, key);
        check(result(tDec) != null, "Decrypt with the key file works");

        // ---- validation messages ----
        onEdt(() -> tEnc.setInputs(List.of(mp4)));
        check(status(tEnc).contains("Unsupported file type"), "Text tab rejects a video -> " + status(tEnc));
        run(tEnc, List.of(txt), PW, "different-password", null);
        check(result(tEnc) == null && status(tEnc).contains("do not match"), "mismatched confirm password rejected");
        run(tEnc, List.of(txt), "short", "short", null);
        check(result(tEnc) == null && status(tEnc).contains("at least 8"), "short password rejected");
        run(tEnc, List.of(txt), "", "", null);
        check(result(tEnc) == null && status(tEnc).contains("password, or choose a key file"), "no password and no key file rejected");
        onEdt(() -> tDec.setInputs(List.of(txt)));
        check(status(tDec).contains("not a SecureText"), "Decrypt tab rejects a plain file -> " + status(tDec));
        onEdt(() -> tEnc.setInputs(List.of(folder)));
        check(status(tEnc).contains("Folders tab"), "Text tab points folders to the Folders tab");

        // ---- history log ----
        HistoryLog log = HistoryLog.get();
        long ok = log.entries().stream().filter(e -> e.result().equals("SUCCESS")).count();
        long failedOps = log.entries().stream().filter(e -> e.result().equals("FAILED")).count();
        check(ok >= 20 && failedOps >= 6, "History log has " + ok + " successes and " + failedOps + " failures");
        String raw = Files.readString(log.file());
        check(!raw.contains("Str0ng") && !raw.contains("wrong-password"),
                "History file contains no passwords");
        check(raw.contains("holiday.png") && raw.contains("Project Files"), "History records file names");
        int[] rows = new int[1];
        onEdt(() -> { content.history().reload(); rows[0] = content.history().visibleRows(); });
        check(rows[0] == log.entries().size(), "History page lists every operation (" + rows[0] + ")");

        // ---- screenshots: light, dark, history, settings, compact ----
        mode(FileOperationPanel.Kind.FOLDER, FileOperationPanel.Mode.ENCRYPT);
        onEdt(() -> fEnc.setInputs(List.of(folder)));
        Thread.sleep(300);
        page("FOLDER");
        shot("ui-folder-encrypt-light.png", 1180, 780);
        page("HISTORY");
        shot("ui-history-light.png", 1180, 780);
        page("SETTINGS");
        shot("ui-settings-light.png", 1180, 780);

        onEdt(() -> { Theme.setDark(true); content.refreshTheme(); });
        page("IMAGE");
        mode(FileOperationPanel.Kind.IMAGE, FileOperationPanel.Mode.DECRYPT);
        shot("ui-image-decrypted-dark.png", 1180, 780);
        page("HISTORY");
        shot("ui-history-dark.png", 1180, 780);
        page("TEXT");
        mode(FileOperationPanel.Kind.TEXT, FileOperationPanel.Mode.ENCRYPT);
        shot("ui-text-encrypt-dark-compact.png", 900, 640);
        boolean[] compact = new boolean[1];
        onEdt(() -> compact[0] = content.isCompact());
        check(compact[0], "sidebar collapses to icons on a narrow window");
        onEdt(() -> { Theme.setDark(false); content.refreshTheme(); });

        System.out.println(failed == 0 ? "\nAll UI checks passed" : "\n" + failed + " UI check(s) FAILED");
        try (var s = Files.walk(dir)) { s.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete()); }
        System.exit(failed == 0 ? 0 : 1);
    }
}
