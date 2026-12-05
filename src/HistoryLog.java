import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * HistoryLog - a persistent record of every encrypt / decrypt / save operation.
 *
 * One tab-separated line per operation in {@code ~/.securetext/history.tsv}
 * (override the folder with the system property {@code securetext.home}).
 * It stores WHAT happened (time, action, file name, size, outcome, duration, error text),
 * never passwords, key files or file contents.
 */
public final class HistoryLog {

    public record Entry(Instant time, String action, String kind, String name,
                        long size, String result, long millis, String detail) { }

    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";
    public static final String CANCELLED = "CANCELLED";

    private static final int MAX_ENTRIES = 5000;
    private static final String HEADER = "time\taction\tkind\tname\tsize\tresult\tmillis\tdetail";
    private static HistoryLog instance;

    private final Path file;
    private final List<Entry> entries = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** Shared instance used by the application. */
    public static synchronized HistoryLog get() {
        if (instance == null) {
            String home = System.getProperty("securetext.home");
            Path dir = home != null ? Paths.get(home) : Paths.get(System.getProperty("user.home"), ".securetext");
            instance = new HistoryLog(dir.resolve("history.tsv"));
        }
        return instance;
    }

    public HistoryLog(Path file) {
        this.file = file;
        load();
    }

    public Path file() { return file; }

    public void addListener(Runnable r) { listeners.add(r); }

    /** Record one operation. Never throws: a logging problem must not break the app. */
    public synchronized void add(Entry e) {
        entries.add(e);
        try {
            Files.createDirectories(file.getParent());
            boolean fresh = !Files.exists(file) || Files.size(file) == 0;
            StringBuilder sb = new StringBuilder();
            if (fresh) sb.append(HEADER).append('\n');
            sb.append(toLine(e)).append('\n');
            Files.writeString(file, sb, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // keep the in-memory entry; the file will be rewritten on the next trim/clear
        }
        notifyListeners();
    }

    public synchronized List<Entry> entries() { return new ArrayList<>(entries); }

    public synchronized void clear() {
        entries.clear();
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) { }
        notifyListeners();
    }

    // ------------------------------------------------------------------

    private synchronized void load() {
        if (!Files.exists(file)) return;
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String line : lines) {
                Entry e = parse(line);
                if (e != null) entries.add(e);
            }
            if (entries.size() > MAX_ENTRIES) {                 // keep the newest entries only
                List<Entry> keep = new ArrayList<>(entries.subList(entries.size() - MAX_ENTRIES, entries.size()));
                entries.clear();
                entries.addAll(keep);
                StringBuilder sb = new StringBuilder(HEADER).append('\n');
                for (Entry e : entries) sb.append(toLine(e)).append('\n');
                Files.writeString(file, sb, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // unreadable log: start empty
        }
    }

    private void notifyListeners() {
        for (Runnable r : listeners) SwingUtilities.invokeLater(r);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static String toLine(Entry e) {
        return String.join("\t", e.time().toString(), clean(e.action()), clean(e.kind()), clean(e.name()),
                Long.toString(e.size()), clean(e.result()), Long.toString(e.millis()), clean(e.detail()));
    }

    private static Entry parse(String line) {
        String[] f = line.split("\t", -1);
        if (f.length < 8 || f[0].equals("time")) return null;
        try {
            return new Entry(Instant.parse(f[0]), f[1], f[2], f[3], Long.parseLong(f[4]), f[5], Long.parseLong(f[6]), f[7]);
        } catch (RuntimeException ex) {
            return null;                                        // skip damaged lines
        }
    }
}
