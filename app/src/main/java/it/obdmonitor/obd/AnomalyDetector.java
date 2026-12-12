package it.obdmonitor.obd;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Riconosce i valori anomali. Le soglie sono indicative e generiche, non quelle del costruttore.
 * Ogni anomalia viene segnalata una volta quando inizia, dopo alcune letture di fila, e di nuovo
 * solo se il valore torna normale e poi ricade fuori soglia.
 */
public final class AnomalyDetector {
    private static final int CONFIRM = 3;       // letture di fila per confermare
    private static final int SILENT = 5;        // mancate risposte di fila

    private final Map<String, Integer> streak = new HashMap<>();
    private final Set<String> active = new HashSet<>();
    private final Set<Pid> seen = new HashSet<>();
    private Double rpm;

    /** Restituisce la descrizione di una nuova anomalia, oppure null. */
    public String check(Pid p, Double v) {
        if (p == Pid.RPM) rpm = v;
        if (p == Pid.BOOST || p == Pid.VOLTAGE) return null;    // derivato / già coperto dalla batteria
        if (v != null) seen.add(p);

        // un sensore che rispondeva e smette, mentre la centralina dà ancora i giri
        boolean silent = v == null && p != Pid.RPM && rpm != null && seen.contains(p);
        if (update(p + ":muto", silent, SILENT)) return p.label + ": il sensore ha smesso di rispondere";
        if (v == null) return null;

        boolean running = running();
        String problem = null;
        switch (p) {
            case COOLANT:
            case OIL_TEMP:
            case INTAKE_TEMP:
            case AMBIENT: {
                if (update(p + ":assente", v <= -40, CONFIRM)) {
                    return describe(p, v, "segnale assente o sensore scollegato");
                }
                double max = p == Pid.COOLANT ? 110 : p == Pid.OIL_TEMP ? 130 : p == Pid.INTAKE_TEMP ? 80 : 60;
                if (update(p + ":alta", v > max, CONFIRM)) problem = "temperatura troppo alta";
                break;
            }
            case MAF:
                if (update(p + ":zero", running && v < 1, CONFIRM)) problem = "nessun flusso d'aria a motore acceso";
                break;
            case MAP:
                if (update(p + ":bassa", running && v < 10, CONFIRM)) problem = "pressione troppo bassa";
                if (update(p + ":fondo", v >= 255, CONFIRM)) problem = "fondo scala, la pressione può essere più alta";
                break;
            case STFT:
            case LTFT: {
                double max = p == Pid.STFT ? 25 : 15;
                if (update(p + ":fuori", running && Math.abs(v) > max, CONFIRM)) {
                    problem = v > 0 ? "miscela magra, correzione eccessiva" : "miscela grassa, correzione eccessiva";
                }
                break;
            }
            default:
                break;
        }
        return problem == null ? null : describe(p, v, problem);
    }

    /** Controlla la tensione letta dall'adattatore, es. "14.1V". */
    public String checkVoltage(String text) {
        double v;
        try {
            v = Double.parseDouble(text.replace("V", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
        boolean running = running();
        String value = String.format(Locale.ROOT, "Batteria %.1f V: ", v);
        if (update("batteria:alta", v > 15.2, CONFIRM)) return value + "tensione di ricarica troppo alta";
        if (update("batteria:ricarica", running && v < 12.4, CONFIRM)) {
            return value + "a motore acceso, possibile problema di ricarica";
        }
        if (update("batteria:scarica", !running && v < 11.8, CONFIRM)) return value + "batteria scarica";
        return null;
    }

    private boolean running() {
        return rpm != null && rpm > 500;
    }

    private static String describe(Pid p, double v, String problem) {
        return String.format(Locale.ROOT, "%s %." + p.decimals + "f %s: %s", p.label, v, p.unit, problem);
    }

    /** true solo nel momento in cui l'anomalia viene confermata. */
    private boolean update(String key, boolean bad, int needed) {
        boolean on = active.contains(key);
        if (bad == on) {                        // nessun cambiamento di stato
            streak.remove(key);
            return false;
        }
        int n = streak.containsKey(key) ? streak.get(key) + 1 : 1;
        if (n < needed) {
            streak.put(key, n);
            return false;
        }
        streak.remove(key);
        if (bad) active.add(key);
        else active.remove(key);
        return bad;
    }
}
