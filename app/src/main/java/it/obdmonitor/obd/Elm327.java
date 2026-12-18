package it.obdmonitor.obd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Comandi verso l'ELM327: un comando alla volta, la risposta termina con '>'. */
public final class Elm327 {
    /** Nessuna risposta entro il tempo previsto. */
    public static final class Timeout extends IOException {
        Timeout(String message) { super(message); }
    }

    /**
     * Protocolli in ordine di tentativo: prima i CAN, poi la ricerca automatica ("0"), che su alcuni
     * cloni si blocca, infine K-line e J1850.
     */
    private static final String[] PROTOCOLS = {"6", "7", "8", "9", "0", "5", "4", "3", "1", "2"};
    private static final int TRACE_LINES = 400;
    private static final int FAILURE_LINES = 60;
    private static final int MAX_DROPS = 3;
    private static final int OK = 0, NO_DATA = 1, TIMEOUT = 2, UNREADABLE = 3;

    private InputStream in;
    private OutputStream out;
    private Transport transport;                // serve solo per ricollegarsi
    long reconnectPauseMs = 3000;
    private final Deque<String> trace = new ArrayDeque<>();
    private final Deque<String> failures = new ArrayDeque<>();      // letture non valide, con la risposta
    private final Map<Pid, int[]> stats = new EnumMap<>(Pid.class);  // per parametro: ok, nessun dato, timeout, illeggibili
    private final long started = System.currentTimeMillis();
    private boolean can;
    private int timeouts;
    long autoSearchMs = 30000;
    long protocolMs = 12000;

    public Elm327(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /** Come sopra, ma può riaprire il collegamento se cade durante la ricerca del protocollo. */
    public Elm327(Transport transport) throws IOException {
        this(transport.in(), transport.out());
        this.transport = transport;
    }

    /** Per i test: accorcia le attese della ricerca del protocollo. */
    public void searchTimeouts(long auto, long each) {
        autoSearchMs = auto;
        protocolMs = each;
        reconnectPauseMs = each;
    }

    public String command(String cmd, long timeoutMs) throws IOException {
        try {
            return exchange(cmd, timeoutMs);
        } catch (Timeout e) {
            throw e;                                    // già annotato
        } catch (IOException e) {
            log(cmd, "errore: " + e.getMessage());
            throw e;
        }
    }

    private String exchange(String cmd, long timeoutMs) throws IOException {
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
            trace.add(elapsed() + cmd + " -> " + clean(reply));
            while (trace.size() > TRACE_LINES) trace.removeFirst();
        }
    }

    private String elapsed() {
        return String.format(Locale.ROOT, "[%.1fs] ", (System.currentTimeMillis() - started) / 1000.0);
    }

    private static String clean(String reply) {
        return reply.trim().replaceAll("[\r\n]+", " | ");
    }

    /** Conta l'esito di una lettura; reply è la risposta quando la lettura non è valida. */
    private void count(Pid pid, int outcome, String reply) {
        synchronized (trace) {
            stats.computeIfAbsent(pid, k -> new int[4])[outcome]++;
            if (outcome == OK) return;
            failures.add(elapsed() + pid.label + ": " + (outcome == TIMEOUT ? "nessuna risposta" : clean(reply)));
            while (failures.size() > FAILURE_LINES) failures.removeFirst();
        }
    }

    /**
     * Quante letture di ogni parametro sono andate a buon fine e perché le altre no, più le ultime
     * risposte non valide. Serve a capire perché un valore compare e scompare.
     */
    public String stats() {
        synchronized (trace) {
            StringBuilder sb = new StringBuilder("Letture per parametro:\n");
            for (Map.Entry<Pid, int[]> e : stats.entrySet()) {
                int[] n = e.getValue();
                sb.append(String.format(Locale.ROOT, "%s: %d ok, %d nessun dato, %d timeout, %d illeggibili\n",
                        e.getKey().label, n[OK], n[NO_DATA], n[TIMEOUT], n[UNREADABLE]));
            }
            if (!failures.isEmpty()) {
                sb.append("\nUltime letture non valide (tempo dall'avvio, parametro, risposta):\n");
                for (String f : failures) sb.append(f).append('\n');
            }
            return sb.toString();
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
        setup();
        Set<Integer> pids = new LinkedHashSet<>();
        int drops = 0;
        for (int n = 0; n < PROTOCOLS.length && pids.isEmpty(); n++) {
            progress.accept("Provo il protocollo " + (n + 1) + " di " + PROTOCOLS.length
                    + (PROTOCOLS[n].equals("0") ? " (ricerca automatica)..." : "..."));
            try {
                pids = probe(PROTOCOLS[n], PROTOCOLS[n].equals("0") ? autoSearchMs : protocolMs);
            } catch (IOException e) {
                // il collegamento è caduto: ci si ricollega e si passa al protocollo successivo
                if (transport == null || ++drops > MAX_DROPS) throw e;
                progress.accept("Collegamento perso, mi ricollego...");
                reconnect();
            }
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

    private void setup() throws IOException {
        command("ATZ", 5000);
        for (String c : new String[] {"ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATST96", "ATI", "ATRV"}) {
            command(c, 3000);
        }
    }

    private void reconnect() throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                transport.close();
                Thread.sleep(reconnectPauseMs);
                transport.open();
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                in = transport.in();
                out = transport.out();
                log("ricollegamento", "riuscito");
                setup();
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                transport.close();
                throw new IOException("Interrotto");
            } catch (IOException e) {
                log("ricollegamento", "errore: " + e.getMessage());
                last = e;
            }
        }
        throw last;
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
            count(pid, TIMEOUT, null);
            if (++timeouts >= 3) throw e;           // un singolo ritardo non chiude il collegamento
            return null;
        }
        int[] data = ObdParser.pidData(r, pid.code, pid.bytes);
        if (data == null) {
            count(pid, r.contains("NO DATA") ? NO_DATA : UNREADABLE, r);
            return null;
        }
        count(pid, OK, null);
        return pid.decode(data);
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
