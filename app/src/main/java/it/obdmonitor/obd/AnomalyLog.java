package it.obdmonitor.obd;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.DataInputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Registro salvato su file: una riga per anomalia, la più recente per prima. */
public final class AnomalyLog {
    private static final int MAX = 500;
    private final File file;
    private final List<String> entries = new ArrayList<>();

    public AnomalyLog(File file) {
        this.file = file;
        if (!file.exists()) return;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            byte[] data = new byte[(int) file.length()];
            in.readFully(data);
            for (String line : new String(data, StandardCharsets.UTF_8).split("\n")) {
                if (!line.isEmpty()) entries.add(line.replace('\t', '\n'));
            }
        } catch (IOException ignored) { }           // registro illeggibile: si riparte vuoti
    }

    /** Ogni voce è "data e ora", a capo, descrizione. */
    public List<String> entries() {
        return entries;
    }

    public void add(long time, String message) {
        String when = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).format(new Date(time));
        entries.add(0, when + "\n" + message);
        while (entries.size() > MAX) entries.remove(entries.size() - 1);
        save();
    }

    public void clear() {
        entries.clear();
        save();
    }

    private void save() {
        StringBuilder sb = new StringBuilder();
        for (String e : entries) sb.append(e.replace('\n', '\t')).append('\n');
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }           // memoria piena: resta in RAM
    }
}
