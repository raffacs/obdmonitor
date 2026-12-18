package it.obdmonitor.obd;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Scarta le letture fisicamente impossibili, come un salto della velocità da 90 a 12 km/h in un
 * secondo, che con alcuni adattatori compaiono a tratti. Una lettura fuori limite viene scartata
 * (restituisce null); se la stessa lettura si ripete {@link #CONFIRM} volte di fila si accetta,
 * perché il riferimento precedente era sbagliato oppure il valore è davvero cambiato.
 * <p>
 * Si filtrano solo i parametri con un'inerzia nota: velocità, giri e temperature. Gli altri
 * (carico, MAP, MAF, correzioni...) cambiano troppo in fretta per dare un limite sensato.
 * I limiti sono larghi di proposito: un valore sbagliato ma credibile (1700 giri che diventano 900)
 * passa, mentre una lettura vera non deve mai essere nascosta a lungo.
 */
public final class ValueFilter {
    private static final int CONFIRM = 3;
    private static final int KEEP = 50;

    private static final class State {
        Double ok;              // ultimo valore accettato
        long okAt;
        Double pending;         // valore fuori limite che si sta ripetendo
        int count;
        int rejected;

        void accept(double v, long now) {
            ok = v;
            okAt = now;
            pending = null;
            count = 0;
        }
    }

    private final Map<Pid, State> states = new EnumMap<>(Pid.class);
    private final Deque<String> log = new ArrayDeque<>();
    private final long started = System.currentTimeMillis();

    /** Salto massimo credibile tra due letture, a parte quello dovuto al tempo trascorso. */
    static double base(Pid p) {
        switch (p) {
            case RPM: return 800;
            case SPEED: return 10;
            case COOLANT:
            case OIL_TEMP: return 5;
            case INTAKE_TEMP: return 10;
            default: return -1;                 // non filtrato
        }
    }

    /** Variazione massima credibile al secondo. */
    static double rate(Pid p) {
        switch (p) {
            case RPM: return 1500;
            case SPEED: return 40;              // oltre 1 g di frenata
            case COOLANT:
            case OIL_TEMP: return 1;
            default: return 5;                  // temperatura aspirazione
        }
    }

    /** Oltre questo intervallo il limite non cresce più. */
    static double maxSeconds(Pid p) {
        return p == Pid.RPM ? 3 : 10;
    }

    /** Valore da mostrare: quello letto, oppure null se è stato scartato o non c'era. */
    public synchronized Double filter(Pid pid, Double value, long nowMs) {
        if (value == null || base(pid) < 0) return value;
        State s = states.computeIfAbsent(pid, k -> new State());
        if (s.ok == null) {
            s.accept(value, nowMs);
            return value;
        }
        double dt = Math.min((nowMs - s.okAt) / 1000.0, maxSeconds(pid));
        if (Math.abs(value - s.ok) <= base(pid) + rate(pid) * dt) {
            s.accept(value, nowMs);
            return value;
        }
        s.rejected++;
        note(nowMs, pid, value, s.ok);
        if (s.pending != null && Math.abs(value - s.pending) <= base(pid)) s.count++;
        else {
            s.pending = value;
            s.count = 1;
        }
        if (s.count < CONFIRM) return null;
        s.accept(value, nowMs);
        return value;
    }

    private void note(long now, Pid pid, double value, double last) {
        log.add(String.format(Locale.ROOT, "[%.1fs] %s: letto %.0f, ultimo valido %.0f",
                (now - started) / 1000.0, pid.label, value, last));
        while (log.size() > KEEP) log.removeFirst();
    }

    /** Elenco delle letture scartate, per la diagnostica. */
    public synchronized String summary() {
        StringBuilder sb = new StringBuilder("Letture scartate perché impossibili:\n");
        boolean any = false;
        for (Map.Entry<Pid, State> e : states.entrySet()) {
            if (e.getValue().rejected == 0) continue;
            any = true;
            sb.append(e.getKey().label).append(": ").append(e.getValue().rejected).append('\n');
        }
        if (!any) return sb.append("nessuna\n").toString();
        for (String line : log) sb.append(line).append('\n');
        return sb.toString();
    }
}
