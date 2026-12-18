package it.obdmonitor.obd;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Thread che collega l'adattatore e legge i parametri in continuazione. */
public final class Session extends Thread {
    public interface Listener {
        void onStatus(String text);
        void onReady(List<Pid> pids);
        void onValue(Pid pid, Double value);
        void onVoltage(String volts);
        void onDtcs(List<String> stored, List<String> pending);
        void onCleared(boolean ok);
        void onClosed(String error);            // null se chiusa dall'utente
    }

    private interface Job { void run(Elm327 elm) throws IOException; }

    private final Transport transport;
    private final Listener listener;
    private final ConcurrentLinkedQueue<Job> jobs = new ConcurrentLinkedQueue<>();
    private volatile boolean running = true;
    private volatile Elm327 elm327;
    private final ValueFilter filter = new ValueFilter();

    /** Dialogo con l'adattatore, vuoto se il Bluetooth non si è collegato. */
    public String trace() {
        Elm327 e = elm327;
        return e == null ? "" : e.trace();
    }

    /** Esito delle letture, valori scartati e dialogo con l'adattatore; vuoto se non si è collegato. */
    public String diagnostics() {
        Elm327 e = elm327;
        if (e == null) return "";
        return e.stats() + "\n" + filter.summary() + "\nDialogo con l'adattatore (comandi più recenti):\n" + e.trace();
    }

    public Session(Transport transport, Listener listener) {
        this.transport = transport;
        this.listener = listener;
    }

    public void requestDtcs() {
        jobs.add(elm -> listener.onDtcs(elm.readDtcs(false), elm.readDtcs(true)));
    }

    public void requestClear() {
        jobs.add(elm -> listener.onCleared(elm.clearDtcs()));
    }

    public void shutdown() {
        running = false;
        interrupt();
        try { transport.close(); } catch (IOException ignored) { }
    }

    @Override public void run() {
        String error = null;
        try {
            listener.onStatus("Collegamento all'adattatore...");
            transport.open();
            Elm327 elm = new Elm327(transport);
            elm327 = elm;
            Set<Integer> supported = elm.initialize(listener::onStatus);
            List<Pid> pids = new ArrayList<>();
            for (Pid p : Pid.values()) {
                int needed = p == Pid.BOOST ? Pid.MAP.code : p.code;
                if (supported.contains(needed)) pids.add(p);
            }
            listener.onReady(pids);
            listener.onStatus("Connesso");
            Double map = null;
            Double baro = supported.contains(Pid.BARO.code) ? elm.read(Pid.BARO) : null;
            while (running) {
                listener.onVoltage(elm.batteryVoltage());
                runJobs(elm);
                for (Pid p : pids) {
                    if (!running) break;
                    Double value = p == Pid.BOOST ? Pid.boost(map, baro)
                            : filter.filter(p, elm.read(p), System.currentTimeMillis());
                    if (p == Pid.MAP) map = value;
                    if (p == Pid.BARO) baro = value;
                    listener.onValue(p, value);
                    runJobs(elm);
                }
                Thread.sleep(50);
            }
        } catch (IOException | RuntimeException e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        } catch (InterruptedException ignored) {
        } finally {
            try { transport.close(); } catch (IOException ignored) { }
            listener.onClosed(running ? error : null);
        }
    }

    private void runJobs(Elm327 elm) throws IOException {
        for (Job job; (job = jobs.poll()) != null; ) job.run(elm);
    }
}
