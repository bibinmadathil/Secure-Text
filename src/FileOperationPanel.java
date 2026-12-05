import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * FileOperationPanel - one reusable screen: choose (or drop) a file, enter a password and/or
 * pick a key file, process it in the background with a progress bar, preview the result and
 * save it. The same class serves every tab (Text, Image, Video, Files, Folders) in both Encrypt
 * and Decrypt mode; only {@link Kind} and {@link Mode} differ.
 *
 * All crypto runs on a SwingWorker thread so the window never freezes. Every operation is
 * written to the {@link HistoryLog} (never including passwords or key material).
 */
public class FileOperationPanel extends JPanel {

    public enum Mode { ENCRYPT, DECRYPT }

    public enum Kind {
        TEXT("Text", "text file", "text", false, false, "txt"),
        IMAGE("Images", "image", "image", false, false, "png", "jpg", "jpeg", "gif", "bmp"),
        VIDEO("Videos", "video", "video", false, false, "mp4", "mkv", "avi", "mov", "webm", "wmv", "flv", "m4v"),
        FILES("Files", "document", "file", true, false,
                "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "csv", "md", "epub", "zip"),
        FOLDER("Folders", "folder", "folder", true, true);

        final String title;
        final String noun;
        final String icon;
        final boolean acceptsAny;
        final boolean folder;
        final Set<String> extensions;

        Kind(String title, String noun, String icon, boolean acceptsAny, boolean folder, String... exts) {
            this.title = title;
            this.noun = noun;
            this.icon = icon;
            this.acceptsAny = acceptsAny;
            this.folder = folder;
            this.extensions = new LinkedHashSet<>(Arrays.asList(exts));
        }

        String extensionList() {
            StringBuilder sb = new StringBuilder();
            for (String e : extensions) sb.append(sb.length() == 0 ? "" : ", ").append('.').append(e);
            return sb.toString();
        }

        String dropHint() {
            if (folder) return "A folder, or several files at once";
            if (acceptsAny) return "PDF, Word, Excel, PowerPoint, ZIP... any file type";
            return extensionList();
        }
    }

    private interface Job<T> {
        T run(FileCrypto.Progress progress, BooleanSupplier cancelled) throws Exception;
    }

    private record Result(FileCrypto.Header header, Path output, long millis, long inputBytes) { }

    private static final Set<String> IMAGE_EXTS = Kind.IMAGE.extensions;
    private static final Set<String> VIDEO_EXTS = Kind.VIDEO.extensions;
    private static final int PREVIEW_TEXT_BYTES = 20_000;
    private static File lastDir = new File(System.getProperty("user.home"));

    private final Kind kind;
    private final Mode mode;
    private final FileCrypto crypto;
    private final HistoryLog history = HistoryLog.get();

    // state
    private List<Path> inputs = List.of();
    private long inputSize;
    private FileCrypto.Header inputHeader;      // decrypt mode: header of the chosen file
    private Path keyFile;
    private Path resultFile;
    private FileCrypto.Header resultHeader;
    private Path savedPath;
    private boolean busy;
    private SwingWorker<?, ?> activeWorker;
    private int previewToken;

    // widgets
    private final Ui.DropZone dropZone = new Ui.DropZone();
    private final JLabel fileInfo = Ui.label(" ", Ui.Role.SMALL);
    private final Ui.Field password = new Ui.Field();
    private final Ui.Field confirm = new Ui.Field();
    private final Ui.Check showPassword = new Ui.Check("Show");
    private final Ui.Meter meter = new Ui.Meter();
    private final JLabel strengthText = Ui.label(" ", Ui.Role.SMALL);
    private final JLabel keyLabel = Ui.label("No key file selected", Ui.Role.MUTED);
    private final Ui.Button keyChoose = new Ui.Button("Choose key file", "key", Ui.Kind.SECONDARY);
    private final Ui.Button keyGenerate = new Ui.Button("Create new", "plus", Ui.Kind.GHOST);
    private final Ui.Button keyClear = new Ui.Button("", "x", Ui.Kind.GHOST);
    private final Ui.Button startButton;
    private final Ui.Button cancelButton = new Ui.Button("Cancel", null, Ui.Kind.DANGER);
    private final Ui.Button saveButton = new Ui.Button("Save as...", "download", Ui.Kind.SECONDARY);
    private final Ui.Button openButton;
    private final Ui.Progress bar = new Ui.Progress();
    private final Ui.WrappedText status = new Ui.WrappedText();
    private final JPanel previewCards = new JPanel(new CardLayout());
    private final JTextArea textPreview = new JTextArea();
    private final ImageView imagePreview = new ImageView();
    private final Ui.InfoView infoPreview = new Ui.InfoView();
    private final char defaultEcho = password.getEchoChar();
    private final Timer dropFade = new Timer(220, e -> dropZone.setHot(false));

    private final TransferHandler fileDrop = new TransferHandler() {
        @Override
        public boolean canImport(TransferSupport support) {
            boolean ok = !busy && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            if (ok) {
                dropZone.setHot(true);
                dropFade.restart();
            }
            return ok;
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean importData(TransferSupport support) {
            if (!canImport(support)) return false;
            dropZone.setHot(false);
            try {
                List<File> files = (List<File>) support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                List<Path> paths = new ArrayList<>();
                for (File f : files) paths.add(f.toPath());
                setInputs(paths);
                return !paths.isEmpty();
            } catch (Exception e) {
                setStatus("Could not read the dropped file.", Theme.err());
                return false;
            }
        }
    };

    public FileOperationPanel(Kind kind, Mode mode, FileCrypto crypto) {
        super(null);
        this.kind = kind;
        this.mode = mode;
        this.crypto = crypto;
        boolean enc = mode == Mode.ENCRYPT;
        startButton = new Ui.Button(enc ? "Encrypt" : "Decrypt", enc ? "lock" : "unlock", Ui.Kind.PRIMARY);
        openButton = new Ui.Button(enc ? "Show folder" : "Open", "open", Ui.Kind.GHOST);
        dropFade.setRepeats(false);
        setOpaque(false);
        buildUi();
        refreshButtons();
        showIdlePreview();
    }

    // ------------------------------------------------------------------
    // UI construction
    // ------------------------------------------------------------------

    private void buildUi() {
        boolean enc = mode == Mode.ENCRYPT;

        // ---- left: form ----
        JPanel form = new ScrollPanel(new GridBagLayout());
        form.setOpaque(false);
        int y = 0;

        dropZone.setTexts(
                enc ? "Drop your " + kind.noun + " here" : "Drop an encrypted file here",
                "or click to browse",
                enc ? kind.dropHint() : ".stxt files made by SecureText");
        dropZone.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) { if (!busy) browse(); }
        });
        row(form, dropZone, y++, 0);
        row(form, fileInfo, y++, 6);

        row(form, Ui.label(enc ? "PASSWORD" : "PASSWORD", Ui.Role.SECTION), y++, 14);
        JPanel pwRow = new JPanel(new BorderLayout(10, 0));
        pwRow.setOpaque(false);
        pwRow.add(password, BorderLayout.CENTER);
        showPassword.addActionListener(e -> {
            char echo = showPassword.isSelected() ? (char) 0 : defaultEcho;
            password.setEchoChar(echo);
            confirm.setEchoChar(echo);
        });
        pwRow.add(showPassword, BorderLayout.EAST);
        row(form, pwRow, y++, 4);

        if (enc) {
            row(form, Ui.label("CONFIRM PASSWORD", Ui.Role.SECTION), y++, 10);
            row(form, confirm, y++, 4);
            JPanel meterRow = new JPanel(new BorderLayout(10, 0));
            meterRow.setOpaque(false);
            meterRow.add(meter, BorderLayout.CENTER);
            meterRow.add(strengthText, BorderLayout.EAST);
            row(form, meterRow, y++, 10);
            password.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { updateStrength(); }
                public void removeUpdate(DocumentEvent e) { updateStrength(); }
                public void changedUpdate(DocumentEvent e) { updateStrength(); }
            });
            updateStrength();
        }

        row(form, Ui.label("KEY FILE  (OPTIONAL)", Ui.Role.SECTION), y++, 14);
        row(form, keyLabel, y++, 4);
        JPanel keyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        keyRow.setOpaque(false);
        keyChoose.addActionListener(e -> chooseKeyFile());
        keyGenerate.addActionListener(e -> createKeyFile());
        keyClear.addActionListener(e -> setKeyFile(null));
        keyClear.setToolTipText("Remove key file");
        keyClear.setPreferredSize(new Dimension(40, 40));
        keyRow.add(keyChoose);
        if (enc) keyRow.add(keyGenerate);
        keyRow.add(keyClear);
        row(form, keyRow, y++, 6);

        startButton.addActionListener(e -> startProcessing());
        cancelButton.addActionListener(e -> { if (activeWorker != null) activeWorker.cancel(false); });
        password.addActionListener(e -> { if (startButton.isEnabled()) startProcessing(); });
        confirm.addActionListener(e -> { if (startButton.isEnabled()) startProcessing(); });
        saveButton.addActionListener(e -> saveResult());
        openButton.addActionListener(e -> openSaved());

        GridBagConstraints filler = new GridBagConstraints();
        filler.gridy = y;
        filler.weighty = 1;
        form.add(Box.createVerticalGlue(), filler);

        // action area stays pinned at the bottom of the card so it never scrolls out of view
        JPanel footer = new JPanel(new GridBagLayout());
        footer.setOpaque(false);
        JPanel actions = new JPanel(new GridLayout(1, 2, 10, 0));
        actions.setOpaque(false);
        actions.add(startButton);
        actions.add(cancelButton);
        row(footer, actions, 0, 14);
        row(footer, bar, 1, 12);
        row(footer, status, 2, 6);
        JPanel resultRow = new JPanel(new GridLayout(1, 2, 10, 0));
        resultRow.setOpaque(false);
        resultRow.add(saveButton);
        resultRow.add(openButton);
        row(footer, resultRow, 3, 4);

        Ui.Card left = new Ui.Card(new BorderLayout());
        left.add(Ui.scroll(form), BorderLayout.CENTER);
        left.add(footer, BorderLayout.SOUTH);

        // ---- right: preview ----
        textPreview.setEditable(false);
        textPreview.setLineWrap(true);
        textPreview.setWrapStyleWord(true);
        textPreview.setMargin(new Insets(10, 10, 10, 10));
        textPreview.setFont(Theme.font(13f, Font.PLAIN));
        previewCards.setOpaque(false);
        previewCards.add(infoPreview, "info");
        previewCards.add(Ui.scroll(textPreview), "text");
        previewCards.add(imagePreview, "image");
        Ui.Card right = new Ui.Card(new BorderLayout(0, 10));
        right.add(Ui.label("PREVIEW", Ui.Role.SECTION), BorderLayout.NORTH);
        right.add(previewCards, BorderLayout.CENTER);

        setLayout(new TwoColumns());
        add(left);
        add(right);

        for (JComponent c : new JComponent[] {this, form, dropZone, textPreview, imagePreview, infoPreview, left, right}) {
            c.setTransferHandler(fileDrop);
        }
        setStatus(enc ? "Choose a " + kind.noun + " to begin." : "Choose an encrypted .stxt file to begin.", Theme.muted());
    }

    private static void row(JPanel form, JComponent c, int row, int topGap) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.gridy = row;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.NORTHWEST;
        g.insets = new Insets(topGap, 0, 0, 0);
        form.add(c, g);
    }

    // ------------------------------------------------------------------
    // Choosing inputs
    // ------------------------------------------------------------------

    private void browse() {
        JFileChooser fc = new JFileChooser(lastDir);
        boolean enc = mode == Mode.ENCRYPT;
        if (enc && kind.folder) {
            fc.setDialogTitle("Choose a folder or files to encrypt");
            fc.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
            fc.setMultiSelectionEnabled(true);
        } else if (enc) {
            fc.setDialogTitle("Choose a " + kind.noun + " to encrypt");
            if (kind.acceptsAny) {
                fc.setFileFilter(new FileNameExtensionFilter("Documents (" + kind.extensionList() + ")",
                        kind.extensions.toArray(new String[0])));
                fc.addChoosableFileFilter(fc.getAcceptAllFileFilter());
            } else {
                fc.setFileFilter(new FileNameExtensionFilter(kind.title + " (" + kind.extensionList() + ")",
                        kind.extensions.toArray(new String[0])));
                fc.setAcceptAllFileFilterUsed(false);
            }
        } else {
            fc.setDialogTitle("Choose an encrypted file");
            fc.setFileFilter(new FileNameExtensionFilter("SecureText files (.stxt)", FileCrypto.FILE_EXTENSION));
        }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastDir = fc.getCurrentDirectory();
            File[] selected = fc.isMultiSelectionEnabled() ? fc.getSelectedFiles() : new File[] {fc.getSelectedFile()};
            List<Path> paths = new ArrayList<>();
            for (File f : selected) paths.add(f.toPath());
            setInputs(paths);
        }
    }

    /** Choose what to process (also the entry point for tests). */
    void setInputs(List<Path> paths) {
        if (busy || paths.isEmpty()) return;
        String note = null;
        FileCrypto.Header header = null;
        long size = 0;
        String shown;
        List<Path> accepted;
        try {
            if (mode == Mode.ENCRYPT && kind.folder) {
                for (Path p : paths) {
                    if (!Files.exists(p) || !Files.isReadable(p)) {
                        setStatus("Cannot read " + p.getFileName() + ".", Theme.err());
                        return;
                    }
                }
                accepted = new ArrayList<>(paths);
                shown = paths.size() == 1 ? paths.get(0).getFileName().toString() : paths.size() + " items selected";
            } else {
                Path p = paths.get(0);
                if (!Files.isRegularFile(p)) {
                    setStatus(Files.isDirectory(p)
                            ? "That is a folder. Use the Folders tab to encrypt a whole folder."
                            : "That is not a file.", Theme.err());
                    return;
                }
                String name = p.getFileName().toString();
                size = Files.size(p);
                if (mode == Mode.ENCRYPT) {
                    if (!kind.acceptsAny && !kind.extensions.contains(FileCrypto.sanitizeExtension(name))) {
                        setStatus("Unsupported file type. Please choose a " + kind.noun + " (" + kind.extensionList() + ").", Theme.err());
                        return;
                    }
                } else {
                    header = FileCrypto.readHeader(p);
                    if (header.isFolder()) {
                        note = "This is an encrypted folder. After decrypting, you choose where to unpack it.";
                    } else if (!header.extension().isEmpty() && !kind.acceptsAny && !kind.extensions.contains(header.extension())) {
                        note = "Note: this was originally a ." + header.extension() + " file, not a " + kind.noun + ". It will still decrypt correctly.";
                    }
                    if (header.needsKeyFile()) {
                        note = (note == null ? "" : note + "\n") + "This file also needs the key file it was encrypted with.";
                    }
                    if (!header.needsPassword()) {
                        note = (note == null ? "" : note + "\n") + "No password is needed, only the key file.";
                    }
                }
                accepted = List.of(p);
                shown = name;
                if (paths.size() > 1) note = (note == null ? "" : note + "\n") + "Only the first of " + paths.size() + " files was used.";
            }
        } catch (FileCrypto.FormatException e) {
            setStatus(e.getMessage(), Theme.err());
            return;
        } catch (IOException e) {
            setStatus("Could not read the file: " + e.getMessage(), Theme.err());
            return;
        }

        discardResult();
        inputs = accepted;
        inputHeader = header;
        inputSize = size;
        dropZone.setChosen(shown);
        fileInfo.setText(describeInput(shown, size, header));
        setStatus("Ready. " + (mode == Mode.ENCRYPT ? "Set a password and/or a key file, then press Encrypt."
                : "Enter the password and press Decrypt.") + (note == null ? "" : "\n" + note), Theme.muted());
        progressReset();
        showInputPreview();
        if (mode == Mode.ENCRYPT && kind.folder) summarizeAsync(accepted);
        refreshButtons();
    }

    private String describeInput(String shown, long size, FileCrypto.Header header) {
        if (mode == Mode.ENCRYPT && kind.folder) return "Counting files...";
        String s = humanSize(size);
        if (header != null) {
            s += header.isFolder() ? ", encrypted folder"
                    : header.extension().isEmpty() ? "" : ", originally ." + header.extension();
        }
        return s;
    }

    private void summarizeAsync(List<Path> paths) {
        new SwingWorker<Archiver.Summary, Void>() {
            @Override
            protected Archiver.Summary doInBackground() throws IOException { return Archiver.summarize(paths); }

            @Override
            protected void done() {
                if (!paths.equals(inputs)) return;
                try {
                    Archiver.Summary s = get();
                    inputSize = s.bytes();
                    fileInfo.setText(s.files() + (s.files() == 1 ? " file" : " files") + ", " + s.folders()
                            + (s.folders() == 1 ? " folder" : " folders") + ", " + humanSize(s.bytes()));
                    showResultlessFolderPreview(s);
                } catch (Exception e) {
                    fileInfo.setText("Could not read the folder contents.");
                }
            }
        }.execute();
    }

    private void showResultlessFolderPreview(Archiver.Summary s) {
        if (resultFile != null) return;
        infoPreview.setContent("folder", rootName(), s.files() + " files in " + s.folders()
                + " folders (" + humanSize(s.bytes()) + ") will be packed and encrypted as a single file.");
        ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
    }

    private String rootName() {
        return inputs.size() == 1 && Files.isDirectory(inputs.get(0))
                ? inputs.get(0).getFileName().toString() : Archiver.BUNDLE_NAME;
    }

    // ------------------------------------------------------------------
    // Key file
    // ------------------------------------------------------------------

    private void chooseKeyFile() {
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setDialogTitle("Choose a key file");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastDir = fc.getCurrentDirectory();
            setKeyFile(fc.getSelectedFile().toPath());
        }
    }

    private void createKeyFile() {
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setDialogTitle("Create a new key file");
        fc.setSelectedFile(new File(lastDir, "my-secret.stxkey"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        lastDir = fc.getCurrentDirectory();
        Path target = fc.getSelectedFile().toPath();
        try {
            FileCrypto.generateKeyFile(target);
            setKeyFile(target);
            setStatus("New key file created. Keep a safe copy: without it, files encrypted with it can never be opened.", Theme.warn());
        } catch (FileAlreadyExistsException e) {
            setStatus("That file already exists. SecureText never overwrites a key file; choose a new name.", Theme.err());
        } catch (IOException e) {
            setStatus("Could not create the key file: " + e.getMessage(), Theme.err());
        }
    }

    /** Select (or clear, with null) the key file. */
    void setKeyFile(Path file) {
        if (file != null) {
            try {
                if (!Files.isRegularFile(file) || Files.size(file) == 0) {
                    setStatus("That key file is empty or not a regular file.", Theme.err());
                    return;
                }
            } catch (IOException e) {
                setStatus("Could not read the key file.", Theme.err());
                return;
            }
        }
        keyFile = file;
        keyLabel.setText(file == null ? "No key file selected" : file.getFileName().toString());
        keyLabel.setToolTipText(file == null ? null : file.toString());
        keyLabel.setForeground(file == null ? Theme.muted() : Theme.text());
        refreshButtons();
    }

    // ------------------------------------------------------------------
    // Processing
    // ------------------------------------------------------------------

    private void startProcessing() {
        if (inputs.isEmpty()) {
            setStatus("Choose a file first.", Theme.err());
            return;
        }
        char[] pw = password.getPassword();
        if (mode == Mode.ENCRYPT) {
            char[] again = confirm.getPassword();
            boolean same = Arrays.equals(pw, again);
            Arrays.fill(again, '\0');
            String problem = null;
            if (pw.length == 0 && keyFile == null) problem = "Enter a password, or choose a key file.";
            else if (pw.length > 0 && pw.length < KeyManager.MIN_PASSWORD_LENGTH)
                problem = "Password must be at least " + KeyManager.MIN_PASSWORD_LENGTH + " characters (or leave it empty to use only a key file).";
            else if (pw.length > 0 && !same) problem = "The two passwords do not match.";
            if (problem != null) {
                Arrays.fill(pw, '\0');
                setStatus(problem, Theme.err());
                return;
            }
        } else {
            String problem = null;
            if (inputHeader != null && inputHeader.needsPassword() && pw.length == 0)
                problem = "Enter the password that was used to encrypt this file.";
            else if (inputHeader != null && inputHeader.needsKeyFile() && keyFile == null)
                problem = "This file needs its key file. Choose it under \"Key file\".";
            if (problem != null) {
                Arrays.fill(pw, '\0');
                setStatus(problem, Theme.err());
                return;
            }
        }

        final Path out;
        try {
            out = Files.createTempFile("securetext-", ".tmp");
            out.toFile().deleteOnExit();
        } catch (IOException e) {
            Arrays.fill(pw, '\0');
            setStatus("Could not create a temporary file: " + e.getMessage(), Theme.err());
            return;
        }
        discardResult();
        final boolean encrypting = mode == Mode.ENCRYPT;
        final List<Path> in = inputs;
        final Path key = keyFile;
        final String root = rootName();
        final String logName = kind.folder && encrypting ? root + (in.size() > 1 ? " (" + in.size() + " items)" : "")
                : in.get(0).getFileName().toString();
        final long size = inputSize;

        IntFunction<String> phase = encrypting
                ? (kind.folder ? v -> v < 50 ? "Packing files..." : "Encrypting..." : v -> "Encrypting...")
                : v -> "Decrypting...";

        runJob("Deriving key from password...", phase, (progress, cancelled) -> {
            long bytes = encrypting && kind.folder ? Archiver.summarize(in).bytes() : size;
            long start = System.nanoTime();
            try {
                FileCrypto.Credentials creds = new FileCrypto.Credentials(pw, key);
                FileCrypto.Header h;
                if (encrypting && kind.folder) h = crypto.encryptFolder(in, root, out, creds, progress, cancelled);
                else if (encrypting) h = crypto.encrypt(in.get(0), out, creds, progress, cancelled);
                else h = crypto.decrypt(in.get(0), out, creds, progress, cancelled);
                return new Result(h, out, (System.nanoTime() - start) / 1_000_000, bytes);
            } finally {
                Arrays.fill(pw, '\0');
                crypto.clearKey();
            }
        }, result -> {
            resultFile = result.output();
            resultHeader = result.header();
            password.setText("");
            confirm.setText("");
            long outSize = fileSize(out);
            log(encrypting ? "ENCRYPT" : "DECRYPT", logName, result.inputBytes(), HistoryLog.SUCCESS, result.millis(), "");
            setStatus((encrypting ? "Encrypted" : "Decrypted") + " in " + formatMillis(result.millis()) + " ("
                    + humanSize(outSize) + "). Press \"" + (result.header().isFolder() && !encrypting ? "Unpack to..." : "Save as...")
                    + "\" to keep the result.", Theme.ok());
            showResultPreview(encrypting, outSize);
        }, error -> {
            deleteQuietly(out);
            log(encrypting ? "ENCRYPT" : "DECRYPT", logName, size, HistoryLog.FAILED, 0, friendlyMessage(error));
            setStatus(friendlyMessage(error), Theme.err());
        }, () -> {
            deleteQuietly(out);
            log(encrypting ? "ENCRYPT" : "DECRYPT", logName, size, HistoryLog.CANCELLED, 0, "");
            setStatus("Cancelled. Nothing was written.", Theme.muted());
        });
    }

    /** Run work on a background thread with the progress bar, then report back on the UI thread. */
    private <T> void runJob(String startText, IntFunction<String> phase, Job<T> job,
                            Consumer<T> onSuccess, Consumer<Throwable> onFailure, Runnable onCancel) {
        setBusy(true);
        bar.setValue(0);
        bar.setIndeterminate(true);
        setStatus(startText, Theme.muted());
        SwingWorker<T, Void> w = new SwingWorker<>() {
            @Override
            protected T doInBackground() throws Exception {
                return job.run((done, total) -> setProgress(total <= 0 ? 100 : (int) Math.min(100, done * 100 / total)),
                        this::isCancelled);
            }

            @Override
            protected void done() {
                activeWorker = null;
                setBusy(false);
                bar.setIndeterminate(false);
                if (isCancelled()) {
                    bar.setValue(0);
                    onCancel.run();
                } else {
                    try {
                        T r = get();
                        bar.setValue(100);
                        onSuccess.accept(r);
                    } catch (ExecutionException e) {
                        bar.setValue(0);
                        onFailure.accept(e.getCause());
                    } catch (InterruptedException e) {
                        bar.setValue(0);
                        onFailure.accept(e);
                    }
                }
                refreshButtons();
            }
        };
        w.addPropertyChangeListener(evt -> {
            if (busy && "progress".equals(evt.getPropertyName())) {
                int v = (Integer) evt.getNewValue();
                if (bar.isIndeterminate()) bar.setIndeterminate(false);
                bar.setValue(v);
                setStatus(phase.apply(v), Theme.muted());
            }
        });
        activeWorker = w;
        refreshButtons();
        w.execute();
    }

    private static String friendlyMessage(Throwable t) {
        if (t instanceof GeneralSecurityException || t instanceof FileCrypto.FormatException
                || t instanceof IllegalArgumentException) {
            return t.getMessage();
        }
        if (t instanceof IOException) return "Could not read or write the file: " + t.getMessage();
        if (t instanceof OutOfMemoryError) return "Not enough memory to process this file.";
        return "Unexpected error: " + t;
    }

    // ------------------------------------------------------------------
    // Saving the result
    // ------------------------------------------------------------------

    private boolean resultIsFolderArchive() {
        return mode == Mode.DECRYPT && resultHeader != null && resultHeader.isFolder();
    }

    private void saveResult() {
        if (resultFile == null || busy) return;
        if (resultIsFolderArchive()) {
            JFileChooser fc = new JFileChooser(lastDir);
            fc.setDialogTitle("Choose where to unpack the folder");
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            fc.setApproveButtonText("Unpack here");
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            lastDir = fc.getSelectedFile();
            saveTo(fc.getSelectedFile().toPath());
            return;
        }
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setDialogTitle(mode == Mode.ENCRYPT ? "Save encrypted file" : "Save decrypted file");
        fc.setSelectedFile(new File(lastDir, suggestedName()));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File chosen = fc.getSelectedFile();
        if (mode == Mode.ENCRYPT && !chosen.getName().toLowerCase().endsWith("." + FileCrypto.FILE_EXTENSION)) {
            chosen = new File(chosen.getPath() + "." + FileCrypto.FILE_EXTENSION);
        }
        lastDir = chosen.getParentFile() != null ? chosen.getParentFile() : lastDir;
        Path target = chosen.toPath();
        try {
            if (Files.exists(target)) {
                if (!inputs.isEmpty() && Files.isSameFile(target, inputs.get(0))) {
                    setStatus("Please choose a different name; that would overwrite the source file.", Theme.err());
                    return;
                }
                int answer = JOptionPane.showConfirmDialog(this, target.getFileName() + " already exists. Replace it?",
                        "Replace file?", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (answer != JOptionPane.YES_OPTION) return;
            }
        } catch (IOException e) {
            setStatus("Could not check the destination: " + e.getMessage(), Theme.err());
            return;
        }
        saveTo(target);
    }

    /**
     * Store the result. For a normal result {@code target} is the destination FILE; for an encrypted
     * folder being decrypted it is the DIRECTORY to unpack into. (Also the entry point for tests.)
     */
    void saveTo(Path target) {
        if (resultFile == null || busy) return;
        final Path source = resultFile;
        final boolean unpack = resultIsFolderArchive();
        final String logName = unpack && !inputs.isEmpty() ? inputs.get(0).getFileName().toString() : target.getFileName().toString();
        runJob(unpack ? "Unpacking..." : "Saving...", v -> unpack ? "Unpacking..." : "Saving...", (progress, cancelled) -> {
            long start = System.nanoTime();
            if (unpack) {
                Path root = Archiver.unzip(source, target, progress, cancelled);
                return new Result(null, root, (System.nanoTime() - start) / 1_000_000, 0);
            }
            Path part = target.resolveSibling(target.getFileName() + ".part");
            try {
                Files.copy(source, part, StandardCopyOption.REPLACE_EXISTING);
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(part);
            }
            return new Result(null, target, (System.nanoTime() - start) / 1_000_000, 0);
        }, result -> {
            savedPath = result.output();
            log(unpack ? "UNPACK" : "SAVE", logName, fileSize(source), HistoryLog.SUCCESS, result.millis(), savedPath.toString());
            setStatus((unpack ? "Unpacked to " : "Saved to ") + savedPath, Theme.ok());
        }, error -> {
            log(unpack ? "UNPACK" : "SAVE", logName, fileSize(source), HistoryLog.FAILED, 0, friendlyMessage(error));
            setStatus("Could not " + (unpack ? "unpack" : "save") + ": " + friendlyMessage(error), Theme.err());
        }, () -> {
            log(unpack ? "UNPACK" : "SAVE", logName, fileSize(source), HistoryLog.CANCELLED, 0, "");
            setStatus("Cancelled.", Theme.muted());
        });
    }

    private void openSaved() {
        Path p = savedPath;
        if (p == null || GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return;
        try {
            Path toOpen = mode == Mode.ENCRYPT && !Files.isDirectory(p) ? p.getParent() : p;
            Desktop.getDesktop().open(toOpen.toFile());
        } catch (IOException | RuntimeException e) {
            setStatus("Could not open it: " + e.getMessage(), Theme.err());
        }
    }

    private String suggestedName() {
        String name = inputs.isEmpty() ? "output" : inputs.get(0).getFileName().toString();
        if (mode == Mode.ENCRYPT) {
            return (kind.folder ? rootName() : name) + "." + FileCrypto.FILE_EXTENSION;
        }
        String base = name.toLowerCase().endsWith("." + FileCrypto.FILE_EXTENSION)
                ? name.substring(0, name.length() - FileCrypto.FILE_EXTENSION.length() - 1) : name;
        String ext = resultHeader == null ? "" : resultHeader.extension();
        if (ext.isEmpty() || base.toLowerCase().endsWith("." + ext)) return base;
        return base + "." + ext;
    }

    // ------------------------------------------------------------------
    // Previews
    // ------------------------------------------------------------------

    private void showIdlePreview() {
        boolean enc = mode == Mode.ENCRYPT;
        infoPreview.setContent(enc ? "lock" : "unlock", enc ? "Your preview appears here" : "Nothing decrypted yet",
                enc ? "Choose a " + kind.noun + " on the left. Nothing ever leaves this computer."
                    : "Choose an encrypted file, enter the password, and the result shows up here.");
        ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
    }

    private void showInputPreview() {
        int token = ++previewToken;
        Path p = inputs.get(0);
        if (mode == Mode.DECRYPT) {
            String type = inputHeader != null && inputHeader.isFolder() ? "an encrypted folder"
                    : inputHeader != null && !inputHeader.extension().isEmpty() ? "an encrypted ." + inputHeader.extension() + " file"
                    : "an encrypted file";
            infoPreview.setContent("lock", "Locked", "This is " + type + ". Enter the password (and key file if needed), then press Decrypt.");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
        } else if (kind.folder) {
            infoPreview.setContent("folder", rootName(), "Counting what is inside...");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
        } else if (kind == Kind.TEXT) {
            loadText(p, token);
        } else if (kind == Kind.IMAGE) {
            loadImage(p, token);
        } else {
            String ext = FileCrypto.sanitizeExtension(p.getFileName().toString());
            infoPreview.setContent(iconForExt(ext), p.getFileName().toString(),
                    "No preview for this type, but the whole file will be encrypted (" + humanSize(inputSize) + ").");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
        }
    }

    private void showResultPreview(boolean encrypting, long size) {
        int token = ++previewToken;
        if (encrypting) {
            infoPreview.setContent("lock", "Encrypted (" + humanSize(size) + ")",
                    "The output looks like random data. That is expected: only your password"
                            + (keyFile != null ? " and key file" : "") + " can unlock it.");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
            return;
        }
        String ext = resultHeader.extension();
        if (resultHeader.isFolder()) {
            infoPreview.setContent("folder", "Folder decrypted (" + humanSize(size) + ")",
                    "Press \"Unpack to...\" and choose where the folder should be created. Nothing existing is overwritten.");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
        } else if (ext.equals("txt")) {
            loadText(resultFile, token);
        } else if (IMAGE_EXTS.contains(ext)) {
            loadImage(resultFile, token);
        } else {
            infoPreview.setContent(iconForExt(ext), "Decrypted (" + humanSize(size) + ")",
                    "No preview for this file type. Save it, then open it with your usual app.");
            ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
        }
    }

    private static String iconForExt(String ext) {
        if (IMAGE_EXTS.contains(ext)) return "image";
        if (VIDEO_EXTS.contains(ext)) return "video";
        if (ext.equals("txt") || ext.equals("md")) return "text";
        return "file";
    }

    private void loadText(Path p, int token) {
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws IOException {
                try (InputStream in = Files.newInputStream(p)) {
                    String s = new String(in.readNBytes(PREVIEW_TEXT_BYTES), StandardCharsets.UTF_8);
                    return Files.size(p) > PREVIEW_TEXT_BYTES ? s + "\n\n... (preview truncated)" : s;
                }
            }

            @Override
            protected void done() {
                if (token != previewToken) return;
                try {
                    textPreview.setText(get());
                    textPreview.setCaretPosition(0);
                    ((CardLayout) previewCards.getLayout()).show(previewCards, "text");
                } catch (Exception e) {
                    infoPreview.setContent("text", "No preview", "The file could not be previewed.");
                    ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
                }
            }
        }.execute();
    }

    private void loadImage(Path p, int token) {
        new SwingWorker<BufferedImage, Void>() {
            @Override
            protected BufferedImage doInBackground() throws IOException { return ImageIO.read(p.toFile()); }

            @Override
            protected void done() {
                if (token != previewToken) return;
                try {
                    BufferedImage img = get();
                    if (img == null) {
                        infoPreview.setContent("image", "No preview", "This image format cannot be previewed here, but it is handled normally.");
                        ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
                    } else {
                        imagePreview.setImage(img);
                        ((CardLayout) previewCards.getLayout()).show(previewCards, "image");
                    }
                } catch (Exception e) {
                    infoPreview.setContent("image", "No preview", "The image could not be previewed.");
                    ((CardLayout) previewCards.getLayout()).show(previewCards, "info");
                }
            }
        }.execute();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void log(String action, String name, long size, String result, long millis, String detail) {
        history.add(new HistoryLog.Entry(Instant.now(), action, kind.title, name, size, result, millis, detail));
    }

    private void discardResult() {
        previewToken++;
        if (resultFile != null) deleteQuietly(resultFile);
        resultFile = null;
        resultHeader = null;
        savedPath = null;
        refreshButtons();
    }

    private void progressReset() { bar.setValue(0); }

    private static long fileSize(Path p) {
        try { return Files.size(p); } catch (IOException e) { return 0; }
    }

    private static void deleteQuietly(Path p) {
        try { Files.deleteIfExists(p); } catch (IOException ignored) { }
    }

    private void setBusy(boolean b) {
        busy = b;
        setCursor(b ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : Cursor.getDefaultCursor());
        refreshButtons();
    }

    private void refreshButtons() {
        startButton.setEnabled(!busy && !inputs.isEmpty());
        cancelButton.setEnabled(busy && activeWorker != null);
        saveButton.setText(resultIsFolderArchive() ? "Unpack to..." : "Save as...");
        saveButton.setEnabled(!busy && resultFile != null);
        openButton.setEnabled(!busy && savedPath != null);
        keyChoose.setEnabled(!busy);
        keyGenerate.setEnabled(!busy);
        keyClear.setVisible(keyFile != null);
        keyClear.setEnabled(!busy);
        password.setEnabled(!busy);
        confirm.setEnabled(!busy);
        showPassword.setEnabled(!busy);
        dropZone.setEnabled(!busy);
        repaint();
    }

    private void setStatus(String text, Color color) { status.setText(text, color); }

    private void updateStrength() {
        char[] pw = password.getPassword();
        int length = pw.length;
        int score = strengthScore(pw);
        Arrays.fill(pw, '\0');
        String[] labels = {"Too short", "Weak", "Fair", "Good", "Strong"};
        Color[] colors = {Theme.err(), new Color(0xE0662B), new Color(0xD4A300), new Color(0x5BAA32), Theme.ok()};
        meter.setLevel(length == 0 ? 0 : Math.max(score, 1), colors[score]);
        strengthText.setText(length == 0 ? " " : labels[score]);
        strengthText.setForeground(colors[score]);
    }

    static int strengthScore(char[] pw) {
        if (pw.length < KeyManager.MIN_PASSWORD_LENGTH) return 0;
        boolean lower = false, upper = false, digit = false, symbol = false;
        for (char c : pw) {
            if (Character.isLowerCase(c)) lower = true;
            else if (Character.isUpperCase(c)) upper = true;
            else if (Character.isDigit(c)) digit = true;
            else symbol = true;
        }
        int classes = (lower ? 1 : 0) + (upper ? 1 : 0) + (digit ? 1 : 0) + (symbol ? 1 : 0);
        int score = 1;
        if (pw.length >= 12) score++;
        if (classes >= 3) score++;
        if (pw.length >= 16 || (pw.length >= 12 && classes == 4)) score++;
        return Math.min(score, 4);
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        do { v /= 1024; i++; } while (v >= 1024 && i < units.length - 1);
        return String.format("%.1f %s", v, units[i]);
    }

    static String formatMillis(long ms) {
        return ms < 1000 ? ms + " ms" : String.format("%.1f s", ms / 1000.0);
    }

    // ---- package-private hooks (used by the automated UI tests) ----
    String statusText() { return status.getText(); }
    boolean isBusy() { return busy; }
    Path resultFile() { return resultFile; }
    Path savedPath() { return savedPath; }
    void pressStart() { startButton.doClick(); }
    void enterCredentials(String pw, String confirmPw, Path key) {
        password.setText(pw == null ? "" : pw);
        confirm.setText(confirmPw == null ? "" : confirmPw);
        setKeyFile(key);
    }
    boolean passwordCleared() { return password.getPassword().length == 0; }

    // ------------------------------------------------------------------
    // Layout and small components
    // ------------------------------------------------------------------

    /** Two cards side by side; the form column has a sensible min/max and the preview takes the rest. */
    private static class TwoColumns implements LayoutManager {
        private static final int GAP = 18;

        public void addLayoutComponent(String name, Component comp) { }
        public void removeLayoutComponent(Component comp) { }
        public Dimension preferredLayoutSize(Container p) { return new Dimension(820, 560); }
        public Dimension minimumLayoutSize(Container p) { return new Dimension(560, 360); }

        public void layoutContainer(Container p) {
            Insets in = p.getInsets();
            int w = p.getWidth() - in.left - in.right, h = p.getHeight() - in.top - in.bottom;
            int leftW = Math.max(340, Math.min(470, (int) (w * 0.47)));
            if (w - leftW - GAP < 230) leftW = Math.max(300, w - GAP - 230);
            p.getComponent(0).setBounds(in.left, in.top, leftW, h);
            p.getComponent(1).setBounds(in.left + leftW + GAP, in.top, w - leftW - GAP, h);
        }
    }

    /** Panel whose width always follows the scroll-pane viewport (no sideways scrolling). */
    private static class ScrollPanel extends JPanel implements Scrollable {
        ScrollPanel(LayoutManager lm) { super(lm); }

        public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 18; }
        public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return 80; }
        public boolean getScrollableTracksViewportWidth() { return true; }
        public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport vp && vp.getHeight() > getPreferredSize().height;
        }
    }

    /** Draws an image scaled to fit, keeping its aspect ratio, with rounded corners. */
    private static class ImageView extends JComponent {
        private BufferedImage image;

        void setImage(BufferedImage img) {
            image = img;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            if (image == null) return;
            Graphics2D g2 = Ui.hq(g);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            int pad = 6;
            double scale = Math.min((getWidth() - 2.0 * pad) / image.getWidth(), (getHeight() - 2.0 * pad) / image.getHeight());
            scale = Math.min(scale, 1.0);   // never blow small images up
            int w = Math.max(1, (int) (image.getWidth() * scale));
            int h = Math.max(1, (int) (image.getHeight() * scale));
            int x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
            g2.setClip(new RoundRectangle2D.Double(x, y, w, h, 14, 14));
            g2.drawImage(image, x, y, w, h, null);
            g2.setClip(null);
            g2.setColor(Theme.border());
            g2.draw(new RoundRectangle2D.Double(x, y, w - 1, h - 1, 14, 14));
            g2.dispose();
        }
    }
}
