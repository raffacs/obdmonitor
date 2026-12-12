package it.obdmonitor.obd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;

/** ELM327 simulato, per provare l'app senza auto. */
public final class DemoTransport implements Transport {
    private final ConcurrentLinkedQueue<Integer> reply = new ConcurrentLinkedQueue<>();
    private final StringBuilder command = new StringBuilder();
    private boolean cleared;
    private final long start = System.currentTimeMillis();

    @Override public void open() { }
    @Override public void close() { }

    @Override public InputStream in() {
        return new InputStream() {
            @Override public int available() { return reply.size(); }
            @Override public int read() {
                Integer b = reply.poll();
                return b == null ? -1 : b;
            }
        };
    }

    @Override public OutputStream out() {
        return new OutputStream() {
            @Override public void write(int b) {
                if (b != '\r') {
                    command.append((char) b);
                    return;
                }
                String answer = answer(command.toString()) + "\r\r>";
                command.setLength(0);
                for (char c : answer.toCharArray()) reply.add((int) c);
            }
        };
    }

    private String answer(String cmd) {
        double t = (System.currentTimeMillis() - start) / 1000.0;
        double wave = (Math.sin(t / 3) + 1) / 2;
        switch (cmd) {
            case "ATZ": return "ELM327 v1.5";
            case "ATRV": return "14.1V";
            case "ATDPN": return "A6";
            case "0100": return "4100183B8000";      // 04 05 0B 0C 0D 0F 10 11
            case "03": return cleared ? "4300" : "43020301" + "0420";
            case "07": return "4700";
            case "04": cleared = true; return "44";
            default: break;
        }
        if (cmd.startsWith("AT")) return "OK";
        if (!cmd.startsWith("01")) return "?";
        int pid = Integer.parseInt(cmd.substring(2), 16);
        switch (pid) {
            case 0x04: return hex(pid, (int) (30 + 150 * wave));
            case 0x05: return hex(pid, t > 4 && t < 15 ? 155 : (int) Math.min(130, 60 + t));   // simula un surriscaldamento
            case 0x0B: return hex(pid, (int) (30 + 190 * wave));
            case 0x0C: int rpm = (int) (850 + 2500 * wave) * 4; return hex(pid, rpm >> 8, rpm & 0xFF);
            case 0x0D: return hex(pid, (int) (100 * wave));
            case 0x0F: return hex(pid, 65);
            case 0x10: int maf = (int) (300 + 3000 * wave); return hex(pid, maf >> 8, maf & 0xFF);
            case 0x11: return hex(pid, (int) (35 + 120 * wave));
            default: return "NO DATA";
        }
    }

    private static String hex(int pid, int... data) {
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "41%02X", pid));
        for (int d : data) sb.append(String.format(Locale.ROOT, "%02X", d));
        return sb.toString();
    }
}
