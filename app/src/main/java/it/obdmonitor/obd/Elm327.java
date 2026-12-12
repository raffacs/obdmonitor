package it.obdmonitor.obd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Comandi verso l'ELM327: un comando alla volta, la risposta termina con '>'. */
public final class Elm327 {
    /** Nessuna risposta entro il tempo previsto. */
    public static final class Timeout extends IOException {
        Timeout(String message) { super(message); }
    }

    /** Protocolli OBD-II dell'ELM327: prima i CAN, poi K-line, infine J1850. */
    private static final String[] PROTOCOLS = {"6", "7", "8", "9", "5", "4", "3", "1", "2"};
    private static final int TRACE_LINES = 60;

    private final InputStream in;
    private final OutputStream out;
    private final Deque<String> trace = new ArrayDeque<>();
    private boolean can;
    private int timeouts;
    long autoSearchMs = 30000;
    long protocolMs = 12000;

    public Elm327(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /** Per i test: accorcia le attese della ricerca del protocollo. */
    public void searchTimeouts(long auto, long each) {
        autoSearchMs = auto;
        protocolMs = each;
    }

    public String command(String cmd, long timeoutMs) throws IOException {
        while (in.available() > 0) in.read();           // scarta residui
        send(cmd);
        StringBuilder sb = new StringBuilder();
        if (readUntilPrompt(sb, timeoutMs)) {
            log(cmd, sb.toString());
            return sb.toString();
        }
        log(cmd, sb + " [nessuna risposta completa dopo " + timeoutMs / 1000 + " s]");
        send("");                                       // interrompe il comando in corso
        readUntilPrompt(new StringBuilder(), 2000);
        throw new Timeout("L'adattatore non risponde (" + cmd + ")");
    }

    private void send(String cmd) throws IOException {
        out.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private boolean readUntilPrompt(StringBuilder sb, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (in.available() > 0) {
                int c = in.read();
                if (c < 0) throw new IOException("Connessione chiusa");
                if (c == '>') return true;
                if (c != 0) sb.append((char) c);
            } else {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    throw new IOException("Interrotto");
                }
            }
        }
        return false;
    }

    private void log(String cmd, String reply) {
        synchronized (trace) {
            trace.add(cmd + " -> " + reply.trim().replaceAll("[\r\n]+", " | "));
            while (trace.size() > TRACE_LINES) trace.removeFirst();
        }
    }

    /** Ultimi comandi e risposte, per capire perché un collegamento non riesce. */
    public String trace() {
        synchronized (trace) {
            return String.join("\n", trace);
        }
    }

    /** Inizializza l'adattatore e restituisce i PID supportati dall'auto. */
    public Set<Integer> initialize(Consumer<String> progress) throws IOException {
        command("ATZ", 5000);
        for (String c : new String[] {"ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATST96", "ATI", "ATRV"}) {
            command(c, 3000);
        }
        progress.accept("Ricerca del protocollo dell'auto (può richiedere un paio di minuti)...");
        Set<Integer> pids = probe("0", autoSearchMs);
        for (int i = 0; i < PROTOCOLS.length && pids.isEmpty(); i++) {
            progress.accept("Provo il protocollo " + (i + 1) + " di " + PROTOCOLS.length + "...");
            pids = probe(PROTOCOLS[i], protocolMs);
        }
        if (pids.isEmpty()) {
            throw new IOException("La centralina non risponde con nessun protocollo");
        }
        for (int base = 0x20; base <= 0x40 && pids.contains(base); base += 0x20) {
            pids.addAll(ObdParser.supported(command(String.format("01%02X", base), 5000), base));
        }
        String protocol = command("ATDPN", 3000).trim().replace("A", "");
        // "A6" = automatico, protocollo 6. Da 6 in su è CAN; una "A" da sola è CAN J1939.
        can = protocol.isEmpty() || "6789BC".indexOf(protocol.charAt(0)) >= 0;
        return pids;
    }

    private Set<Integer> probe(String protocol, long timeoutMs) throws IOException {
        command("ATSP" + protocol, 3000);
        try {
            return new LinkedHashSet<>(ObdParser.supported(command("0100", timeoutMs), 0x00));
        } catch (Timeout e) {
            return new LinkedHashSet<>();
        }
    }

    /** Valore di un PID, oppure null se l'auto non lo fornisce. */
    public Double read(Pid pid) throws IOException {
        String r;
        try {
            r = command(String.format("01%02X", pid.code), 5000);
            timeouts = 0;
        } catch (Timeout e) {
            if (++timeouts >= 3) throw e;           // un singolo ritardo non chiude il collegamento
            return null;
        }
        int[] data = ObdParser.pidData(r, pid.code, pid.bytes);
        return data == null ? null : pid.decode(data);
    }

    /** Tensione misurata dall'adattatore sulla presa OBD, es. "14.1V". */
    public String batteryVoltage() throws IOException {
        return command("ATRV", 3000).trim();
    }

    public List<String> readDtcs(boolean pending) throws IOException {
        String r = command(pending ? "07" : "03", 8000);
        int service = pending ? 0x47 : 0x43;
        boolean answered = r.contains("NO DATA");
        for (int[] m : ObdParser.messages(r)) answered |= m[0] == service;
        if (!answered) throw new IOException("Lettura errori non riuscita: " + r.trim());
        return ObdParser.dtcs(r, service, can);
    }

    public boolean clearDtcs() throws IOException {
        for (int[] m : ObdParser.messages(command("04", 8000))) {
            if (m[0] == 0x44) return true;
        }
        return false;
    }
}
