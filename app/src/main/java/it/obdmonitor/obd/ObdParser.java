package it.obdmonitor.obd;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Interpreta le risposte testuali dell'ELM327 (header disattivati, ATH0). */
public final class ObdParser {
    private ObdParser() {}

    /** Un array di byte per ogni messaggio ricevuto; ricompone i messaggi CAN su più righe. */
    public static List<int[]> messages(String response) {
        List<int[]> out = new ArrayList<>();
        StringBuilder multi = null;
        int expected = 0;
        for (String raw : response.split("[\r\n]+")) {
            String line = raw.replace(" ", "").replace(">", "").toUpperCase(Locale.ROOT);
            if (line.matches("[0-9A-F]{3}")) {          // lunghezza di un messaggio multiplo
                flush(out, multi, expected);
                multi = new StringBuilder();
                expected = Integer.parseInt(line, 16);
            } else if (multi != null && line.matches("[0-9A-F]:[0-9A-F]+")) {
                multi.append(line.substring(2));
            } else if (line.matches("([0-9A-F]{2})+")) {
                flush(out, multi, expected);
                multi = null;
                out.add(bytes(line));
            }                                           // il resto è testo (SEARCHING..., NO DATA)
        }
        flush(out, multi, expected);
        return out;
    }

    private static void flush(List<int[]> out, StringBuilder multi, int expected) {
        if (multi == null || multi.length() < 2) return;
        int len = Math.min(multi.length() / 2, expected);
        out.add(bytes(multi.substring(0, len * 2)));
        multi.setLength(0);
    }

    private static int[] bytes(String hex) {
        int[] b = new int[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    /** Byte di dati della risposta a "01 pid", oppure null. */
    public static int[] pidData(String response, int pid, int length) {
        for (int[] m : messages(response)) {
            if (m.length >= 2 + length && m[0] == 0x41 && m[1] == pid) {
                int[] d = new int[length];
                System.arraycopy(m, 2, d, 0, length);
                return d;
            }
        }
        return null;
    }

    /** PID supportati dichiarati dalla risposta a 0100 / 0120 / 0140 (unione di tutte le centraline). */
    public static Set<Integer> supported(String response, int base) {
        Set<Integer> set = new LinkedHashSet<>();
        for (int[] m : messages(response)) {
            if (m.length < 6 || m[0] != 0x41 || m[1] != base) continue;
            for (int i = 0; i < 32; i++) {
                if ((m[2 + i / 8] & (0x80 >> (i % 8))) != 0) set.add(base + i + 1);
            }
        }
        return set;
    }

    /**
     * Codici guasto. service è 0x43 (memorizzati) o 0x47 (in attesa).
     * Sul CAN il secondo byte è il numero di codici; sui protocolli più vecchi no.
     */
    public static List<String> dtcs(String response, int service, boolean can) {
        Set<String> codes = new LinkedHashSet<>();
        for (int[] m : messages(response)) {
            if (m.length < 1 || m[0] != service) continue;
            int start = can ? 2 : 1;
            int max = can && m.length > 1 ? m[1] : Integer.MAX_VALUE;
            for (int i = start, n = 0; i + 1 < m.length && n < max; i += 2, n++) {
                if (m[i] == 0 && m[i + 1] == 0) continue;
                codes.add(String.format(Locale.ROOT, "%c%d%X%02X",
                        "PCBU".charAt(m[i] >> 6), (m[i] >> 4) & 3, m[i] & 0x0F, m[i + 1]));
            }
        }
        return new ArrayList<>(codes);
    }
}
