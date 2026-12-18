import it.obdmonitor.obd.*;
import java.util.*;
import java.util.concurrent.*;

/** Test della logica OBD, senza Android. */
public class ObdTest {
    static int checks;

    static void check(Object got, Object want) {
        checks++;
        if (!Objects.equals(got, want)) throw new AssertionError("atteso " + want + ", ottenuto " + got);
    }

    static double pid(Pid p, String response) {
        return p.decode(ObdParser.pidData(response, p.code, p.bytes));
    }

    static class FakeElm {
        final java.io.ByteArrayOutputStream cmd = new java.io.ByteArrayOutputStream();
        final ArrayDeque<Integer> reply = new ArrayDeque<>();
        String protocol = "0";
        String works = "5";
        String dropOn = "";
        String pidReply;                 // risposta ai comandi 01xx dopo l'inizializzazione
        boolean broken;

        final java.io.InputStream in = new java.io.InputStream() {
            public int available() { return reply.size(); }
            public int read() { return reply.isEmpty() ? -1 : reply.poll(); }
        };

        final java.io.OutputStream out = new java.io.OutputStream() {
            public void write(int b) throws java.io.IOException {
                if (broken) throw new java.io.IOException("Broken pipe");
                if (b != '\r') { cmd.write(b); return; }
                String c = cmd.toString();
                cmd.reset();
                String r = "OK\r>";
                if (c.startsWith("ATSP")) protocol = c.substring(4);
                if (c.equals("0100")) {
                    if (protocol.equals(dropOn)) {
                        broken = true;
                        throw new java.io.IOException("Broken pipe");
                    }
                    r = protocol.equals("0") ? "SEARCHING..."            // mai il prompt
                            : protocol.equals(works) ? "BUS INIT: OK\r4100183B8000\r>" : "UNABLE TO CONNECT\r>";
                }
                if (pidReply != null && c.startsWith("01") && !c.equals("0100")) r = pidReply + "\r>";
                if (c.isEmpty()) r = "STOPPED\r>";
                if (c.equals("ATDPN")) r = "5\r>";
                for (char x : r.toCharArray()) reply.add((int) x);
            }
        };
    }

    public static void main(String[] args) throws Exception {
        check(pid(Pid.RPM, "41 0C 1A F8\r\r"), 1726.0);
        check(pid(Pid.SPEED, "SEARCHING...\r410D32\r"), 50.0);
        check(pid(Pid.COOLANT, "41057B\r"), 83.0);
        check(pid(Pid.MAF, "411001F4\r"), 5.0);
        check(pid(Pid.STFT, "410680\r"), 0.0);
        check(pid(Pid.VOLTAGE, "4142371A\r"), 14.106);
        check(ObdParser.pidData("NO DATA\r", 0x0C, 2), null);
        check(ObdParser.pidData("410C1A\r", 0x0C, 2), null);      // risposta troncata

        check(Pid.boost(201.0, 101.0), 1.0);
        check(Pid.boost(null, 101.0), null);

        AnomalyDetector det = new AnomalyDetector();
        check(det.check(Pid.COOLANT, 115.0), null);
        check(det.check(Pid.COOLANT, 115.0), null);
        check(det.check(Pid.COOLANT, 115.0), "Temp. liquido 115 °C: temperatura troppo alta");
        check(det.check(Pid.COOLANT, 116.0), null);                 // non si ripete
        for (int i = 0; i < 3; i++) check(det.check(Pid.COOLANT, 90.0), null);
        det.check(Pid.COOLANT, 115.0);
        det.check(Pid.COOLANT, 115.0);
        check(det.check(Pid.COOLANT, 115.0) != null, true);         // nuovo episodio
        det.check(Pid.RPM, 800.0);
        det.checkVoltage("12.0V");
        det.checkVoltage("12.0V");
        check(det.checkVoltage("12.0V"), "Batteria 12.0 V: a motore acceso, possibile problema di ricarica");
        det.check(Pid.MAF, 5.0);
        for (int i = 0; i < 4; i++) check(det.check(Pid.MAF, null), null);
        check(det.check(Pid.MAF, null), "Debimetro (MAF): il sensore ha smesso di rispondere");
        det.check(Pid.RPM, null);                                   // quadro spento: niente allarmi
        det.check(Pid.LOAD, 10.0);
        for (int i = 0; i < 9; i++) check(det.check(Pid.LOAD, null), null);

        java.io.File f = java.io.File.createTempFile("log", ".txt");
        AnomalyLog log = new AnomalyLog(f);
        log.add(0, "prima");
        log.add(1000, "seconda");
        check(new AnomalyLog(f).entries(), log.entries());
        check(log.entries().get(0).endsWith("\nseconda"), true);
        log.clear();
        check(new AnomalyLog(f).entries().size(), 0);
        f.delete();

        Set<Integer> s = ObdParser.supported("4100BE3EA813\r", 0x00);
        check(s.containsAll(Arrays.asList(0x01, 0x03, 0x04, 0x05, 0x0C, 0x0D, 0x20)), true);
        check(s.contains(0x02), false);

        // CAN: il secondo byte è il conteggio
        check(ObdParser.dtcs("43020133D016\r", 0x43, true), Arrays.asList("P0133", "U1016"));
        check(ObdParser.dtcs("4300\r", 0x43, true), Collections.emptyList());
        // CAN su più righe
        check(ObdParser.dtcs("00A\r0:430401334016\r1:8123C1000000\r", 0x43, true),
                Arrays.asList("P0133", "C0016", "B0123", "U0100"));
        // protocolli più vecchi: tre codici per riga, riempiti con zeri
        check(ObdParser.dtcs("43013300000000\r43042000000000\r", 0x43, false),
                Arrays.asList("P0133", "P0420"));

        // filtro: scarta i salti impossibili, accetta quelli che si ripetono
        ValueFilter vf = new ValueFilter();
        long now = 0;
        check(vf.filter(Pid.SPEED, 90.0, now += 1000), 90.0);
        check(vf.filter(Pid.SPEED, 88.0, now += 1000), 88.0);
        check(vf.filter(Pid.SPEED, 12.0, now += 1000), null);          // 90 -> 12 in un secondo
        check(vf.filter(Pid.SPEED, 87.0, now += 1000), 87.0);          // torna normale: la serie riparte
        check(vf.filter(Pid.SPEED, 29.0, now += 200), null);         // letture ravvicinate: il limite resta stretto
        check(vf.filter(Pid.SPEED, 30.0, now += 200), null);
        check(vf.filter(Pid.SPEED, 31.0, now += 200), 31.0);         // tre letture coerenti: è il nuovo valore
        check(vf.filter(Pid.SPEED, 90.0, now += 3000), 90.0);        // dopo 3 s 31 -> 90 è credibile
        check(vf.filter(Pid.SPEED, null, now += 1000), null);          // nessuna lettura: resta nessuna lettura
        check(vf.filter(Pid.COOLANT, 88.0, now += 1000), 88.0);
        check(vf.filter(Pid.COOLANT, -39.0, now += 1000), null);
        check(vf.filter(Pid.COOLANT, 89.0, now += 1000), 89.0);
        check(vf.filter(Pid.RPM, 1700.0, now += 1000), 1700.0);
        check(vf.filter(Pid.RPM, 5915.0, now += 1000), null);          // +4200 giri in un secondo
        check(vf.filter(Pid.RPM, 1750.0, now += 1000), 1750.0);
        check(vf.filter(Pid.RPM, 3200.0, now += 1000), 3200.0);        // accelerata vera: passa
        check(vf.filter(Pid.LOAD, 100.0, now += 1000), 100.0);         // non filtrato
        check(vf.filter(Pid.LOAD, 0.0, now += 100), 0.0);
        check(vf.summary().contains("Velocità: 4"), true);
        check(vf.summary().contains("Temp. liquido: 1"), true);
        check(vf.summary().contains("Giri motore: 1"), true);
        check(vf.summary().contains("Velocità: letto 12, ultimo valido 88"), true);

        // ricerca del protocollo: l'automatico non risponde mai, funziona solo il 5
        FakeElm slow = new FakeElm();
        Elm327 elm = new Elm327(slow.in, slow.out);
        elm.searchTimeouts(100, 100);
        check(elm.initialize(t -> { }).contains(0x0C), true);
        check(slow.protocol, "5");
        check(elm.trace().contains("0100 -> SEARCHING... [nessuna risposta completa"), true);

        // letture: l'esito di ognuna viene contato, con la risposta quando non è valida
        slow.pidReply = "NO DATA";
        check(elm.read(Pid.RPM), null);
        slow.pidReply = "CAN ERROR";
        check(elm.read(Pid.RPM), null);
        slow.pidReply = "410C1AF8";
        check(elm.read(Pid.RPM), 1726.0);
        check(elm.stats().contains("Giri motore: 1 ok, 1 nessun dato, 0 timeout, 1 illeggibili"), true);
        check(elm.stats().contains("Giri motore: CAN ERROR"), true);
        check(elm.trace().contains("010C -> 410C1AF8"), true);

        // il collegamento cade sul primo protocollo: ci si ricollega e si prova il successivo
        final FakeElm flaky = new FakeElm();
        flaky.dropOn = "6";
        flaky.works = "7";
        final int[] opened = {0};
        Elm327 again = new Elm327(new Transport() {
            public void open() { opened[0]++; flaky.broken = false; flaky.reply.clear(); }
            public void close() { }
            public java.io.InputStream in() { return flaky.in; }
            public java.io.OutputStream out() { return flaky.out; }
        });
        again.searchTimeouts(100, 100);
        check(again.initialize(t -> { }).contains(0x0C), true);
        check(opened[0], 1);
        check(flaky.protocol, "7");
        check(again.trace().contains("0100 -> errore: Broken pipe"), true);

        // sessione completa con l'adattatore simulato
        final CompletableFuture<List<Pid>> ready = new CompletableFuture<>();
        final CompletableFuture<Double> rpm = new CompletableFuture<>();
        final CompletableFuture<List<String>> dtcs = new CompletableFuture<>();
        final CompletableFuture<Boolean> cleared = new CompletableFuture<>();
        final CompletableFuture<String> closed = new CompletableFuture<>();
        Session session = new Session(new DemoTransport(), new Session.Listener() {
            public void onStatus(String text) { }
            public void onReady(List<Pid> pids) { ready.complete(pids); }
            public void onValue(Pid p, Double v) { if (p == Pid.RPM) rpm.complete(v); }
            public void onVoltage(String v) { }
            public void onDtcs(List<String> a, List<String> b) { dtcs.complete(a); }
            public void onCleared(boolean ok) { cleared.complete(ok); }
            public void onClosed(String error) { closed.complete(String.valueOf(error)); }
        });
        session.start();
        check(ready.get(10, TimeUnit.SECONDS).size(), 9);
        double v = rpm.get(10, TimeUnit.SECONDS);
        check(v >= 850 && v <= 3350, true);
        String diag = session.diagnostics();
        check(diag.contains("Letture per parametro") && diag.contains("Giri motore: "), true);
        check(diag.contains("Letture scartate") && diag.contains("Dialogo con l'adattatore"), true);
        session.requestDtcs();
        check(dtcs.get(10, TimeUnit.SECONDS), Arrays.asList("P0301", "P0420"));
        session.requestClear();
        check(cleared.get(10, TimeUnit.SECONDS), true);
        session.shutdown();
        check(closed.get(10, TimeUnit.SECONDS), "null");

        System.out.println("OK: " + checks + " controlli superati");
    }
}
