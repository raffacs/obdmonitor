package it.obdmonitor.obd;

/** Parametri OBD-II (modo 01) e relative formule SAE J1979. */
public enum Pid {
    RPM(0x0C, "Giri motore", "giri/min", 2, 0),
    SPEED(0x0D, "Velocità", "km/h", 1, 0),
    COOLANT(0x05, "Temp. liquido", "°C", 1, 0),
    OIL_TEMP(0x5C, "Temp. olio", "°C", 1, 0),
    LOAD(0x04, "Carico motore", "%", 1, 0),
    THROTTLE(0x11, "Farfalla", "%", 1, 0),
    INTAKE_TEMP(0x0F, "Temp. aspirazione", "°C", 1, 0),
    MAP(0x0B, "Pressione collettore (MAP)", "kPa", 1, 0),
    BOOST(-1, "Pressione turbo (calcolata)", "bar", 0, 2),
    MAF(0x10, "Debimetro (MAF)", "g/s", 2, 1),
    TIMING(0x0E, "Anticipo", "°", 1, 1),
    FUEL_LEVEL(0x2F, "Carburante", "%", 1, 0),
    FUEL_RATE(0x5E, "Consumo", "L/h", 2, 1),
    STFT(0x06, "Correzione breve", "%", 1, 1),
    LTFT(0x07, "Correzione lunga", "%", 1, 1),
    BARO(0x33, "Pressione atm.", "kPa", 1, 0),
    AMBIENT(0x46, "Temp. esterna", "°C", 1, 0),
    VOLTAGE(0x42, "Tensione centralina", "V", 2, 1),
    RUNTIME(0x1F, "Motore acceso da", "s", 2, 0);

    public final int code;
    public final String label;
    public final String unit;
    public final int bytes;
    public final int decimals;

    Pid(int code, String label, String unit, int bytes, int decimals) {
        this.code = code;
        this.label = label;
        this.unit = unit;
        this.bytes = bytes;
        this.decimals = decimals;
    }

    /** Sovralimentazione in bar: MAP meno pressione atmosferica (101,3 kPa se l'auto non la fornisce). */
    public static Double boost(Double map, Double baro) {
        return map == null ? null : (map - (baro == null ? 101.3 : baro)) / 100;
    }

    public double decode(int[] d) {
        int a = d[0];
        int b = d.length > 1 ? d[1] : 0;
        switch (this) {
            case RPM: return (256 * a + b) / 4.0;
            case COOLANT:
            case OIL_TEMP:
            case INTAKE_TEMP:
            case AMBIENT: return a - 40;
            case LOAD:
            case THROTTLE:
            case FUEL_LEVEL: return a * 100.0 / 255;
            case MAF: return (256 * a + b) / 100.0;
            case TIMING: return a / 2.0 - 64;
            case FUEL_RATE: return (256 * a + b) / 20.0;
            case STFT:
            case LTFT: return (a - 128) * 100.0 / 128;
            case VOLTAGE: return (256 * a + b) / 1000.0;
            case RUNTIME: return 256 * a + b;
            default: return a; // SPEED, MAP, BARO
        }
    }
}
