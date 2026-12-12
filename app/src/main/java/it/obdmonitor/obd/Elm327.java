package it.obdmonitor.obd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Comandi verso l'ELM327: un comando alla volta, la risposta termina con '>'. */
public final class Elm327 {
    private final InputStream in;
    private final OutputStream out;
    private boolean can;

    public Elm327(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    public String command(String cmd, long timeoutMs) throws IOException {
        while (in.available() > 0) in.read();           // scarta residui
        out.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (in.available() > 0) {
                int c = in.read();
                if (c < 0) throw new IOException("Connessione chiusa");
                if (c == '>') return sb.toString();
                if (c != 0) sb.append((char) c);
            } else {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    throw new IOException("Interrotto");
                }
            }
        }
        throw new IOException("L'adattatore non risponde (" + cmd + ")");
    }

    /** Inizializza l'adattatore e restituisce i PID supportati dall'auto. */
    public Set<Integer> initialize() throws IOException {
        command("ATZ", 5000);
        for (String c : new String[] {"ATE0", "ATL0", "ATS0", "ATH0", "ATSP0"}) command(c, 3000);
        String first = command("0100", 15000);          // qui l'ELM cerca il protocollo
        Set<Integer> pids = new LinkedHashSet<>(ObdParser.supported(first, 0x00));
        if (pids.isEmpty()) {
            throw new IOException("L'auto non risponde: gira la chiave su quadro acceso e riprova");
        }
        for (int base = 0x20; base <= 0x40 && pids.contains(base); base += 0x20) {
            pids.addAll(ObdParser.supported(command(String.format("01%02X", base), 3000), base));
        }
        String protocol = command("ATDPN", 3000).trim().replace("A", "");
        // "A6" = automatico, protocollo 6. Da 6 in su è CAN; una "A" da sola è CAN J1939.
        can = protocol.isEmpty() || "6789BC".indexOf(protocol.charAt(0)) >= 0;
        return pids;
    }

    /** Valore di un PID, oppure null se l'auto non lo fornisce. */
    public Double read(Pid pid) throws IOException {
        String r = command(String.format("01%02X", pid.code), 3000);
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
