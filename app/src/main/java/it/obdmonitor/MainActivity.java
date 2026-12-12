package it.obdmonitor;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import it.obdmonitor.obd.DemoTransport;
import it.obdmonitor.obd.Pid;
import it.obdmonitor.obd.Session;
import it.obdmonitor.obd.Transport;

@SuppressLint("MissingPermission")
public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Pid, TextView> values = new EnumMap<>(Pid.class);
    private Session session;
    private Button connect, readErrors, clearErrors;
    private TextView status, voltage;
    private GridLayout grid;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Color.rgb(16, 18, 22));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.addView(page, new LinearLayout.LayoutParams(-1, -1));

        connect = button("Connetti", v -> {
            if (session == null) chooseDevice();
            else session.shutdown();
        });
        page.addView(connect);
        status = text("Non connesso", 14, Color.LTGRAY);
        page.addView(status);
        voltage = text("Batteria: --", 18, Color.WHITE);
        page.addView(voltage);

        grid = new GridLayout(this);
        grid.setColumnCount(2);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(grid);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        readErrors = button("Leggi errori", v -> {
            status.setText("Lettura errori...");
            session.requestDtcs();
        });
        clearErrors = button("Cancella errori", v -> new AlertDialog.Builder(this)
                .setTitle("Cancellare gli errori?")
                .setMessage("Spegne la spia motore e azzera anche i dati di autodiagnosi (utili per la "
                        + "revisione). Fallo a motore spento, con il quadro acceso, e annota prima i codici.")
                .setPositiveButton("Cancella", (d, w) -> { if (session != null) session.requestClear(); })
                .setNegativeButton("Annulla", null)
                .show());
        bottom.addView(readErrors, new LinearLayout.LayoutParams(0, -2, 1));
        bottom.addView(clearErrors, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(bottom);
        setContentView(root);
        setConnected(false);
    }

    // ---------- scelta dell'adattatore ----------

    private void chooseDevice() {
        String[] needed = Build.VERSION.SDK_INT >= 31
                ? new String[] {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}
                : new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : needed) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(needed, 1);
                return;
            }
        }
        showDevices();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        // Fino ad Android 11 la posizione serve solo per la ricerca BLE.
        boolean granted = results.length > 0;
        for (int r : results) granted &= r == PackageManager.PERMISSION_GRANTED;
        if (granted || Build.VERSION.SDK_INT < 31) showDevices();
        else status.setText("Consenti l'accesso ai dispositivi nelle vicinanze");
    }

    private BluetoothAdapter adapter() {
        BluetoothManager m = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        return m == null ? null : m.getAdapter();
    }

    private void showDevices() {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        BluetoothAdapter a = adapter();
        if (a != null && a.isEnabled()) {
            for (BluetoothDevice d : a.getBondedDevices()) {
                names.add(d.getName() + "\n" + d.getAddress());
                boolean ble = d.getType() == BluetoothDevice.DEVICE_TYPE_LE;
                actions.add(() -> start(ble ? new BleTransport(this, d) : new ClassicTransport(d)));
            }
            names.add("Cerca adattatore BLE...");
            actions.add(this::scanBle);
        } else if (a != null) {
            names.add("Attiva il Bluetooth");
            actions.add(() -> startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)));
        }
        names.add("Modalità demo (senza auto)");
        actions.add(() -> start(new DemoTransport()));
        pick("Scegli l'adattatore", names, actions);
    }

    private void scanBle() {
        BluetoothAdapter a = adapter();
        BluetoothLeScanner scanner = a == null ? null : a.getBluetoothLeScanner();
        if (scanner == null) return;
        Map<String, BluetoothDevice> found = new LinkedHashMap<>();
        ScanCallback callback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                if (r.getDevice().getName() != null) found.put(r.getDevice().getAddress(), r.getDevice());
            }
        };
        status.setText("Ricerca BLE in corso...");
        connect.setEnabled(false);
        scanner.startScan(callback);
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            connect.setEnabled(true);
            if (a.isEnabled()) scanner.stopScan(callback);
            status.setText(found.isEmpty() ? "Nessun adattatore BLE trovato" : "Non connesso");
            List<String> names = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            for (BluetoothDevice d : found.values()) {
                names.add(d.getName() + "\n" + d.getAddress());
                actions.add(() -> start(new BleTransport(this, d)));
            }
            if (!names.isEmpty()) pick("Dispositivi BLE", names, actions);
        }, 6000);
    }

    private void pick(String title, List<String> names, List<Runnable> actions) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(names.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .show();
    }

    // ---------- sessione ----------

    private void start(Transport transport) {
        if (session != null) return;
        grid.removeAllViews();
        values.clear();
        session = new Session(transport, new Session.Listener() {
            // le chiamate arrivano dal thread di lettura

            @Override public void onStatus(String text) {
                ui.post(() -> status.setText(text));
            }

            @Override public void onReady(List<Pid> pids) {
                ui.post(() -> {
                    for (Pid p : pids) addTile(p);
                    setConnected(true);
                });
            }

            @Override public void onValue(Pid pid, Double value) {
                ui.post(() -> {
                    TextView v = values.get(pid);
                    if (v != null) v.setText(value == null ? "--"
                            : String.format(Locale.getDefault(), "%." + pid.decimals + "f", value));
                });
            }

            @Override public void onVoltage(String volts) {
                ui.post(() -> voltage.setText("Batteria: " + volts));
            }

            @Override public void onDtcs(List<String> stored, List<String> pending) {
                ui.post(() -> {
                    status.setText("Connesso");
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Codici guasto")
                            .setMessage("Memorizzati: " + list(stored) + "\n\nIn attesa: " + list(pending))
                            .setPositiveButton("OK", null)
                            .show();
                });
            }

            @Override public void onCleared(boolean ok) {
                ui.post(() -> status.setText(ok ? "Errori cancellati" : "La centralina ha rifiutato la cancellazione"));
            }

            @Override public void onClosed(String error) {
                ui.post(() -> {
                    session = null;
                    setConnected(false);
                    connect.setText("Connetti");
                    status.setText(error == null ? "Non connesso" : "Errore: " + error);
                });
            }
        });
        connect.setText("Disconnetti");
        session.start();
    }

    @Override protected void onDestroy() {
        if (session != null) session.shutdown();
        super.onDestroy();
    }

    // ---------- interfaccia ----------

    private static String list(List<String> codes) {
        return codes.isEmpty() ? "nessuno" : String.join(", ", codes);
    }

    private void setConnected(boolean connected) {
        readErrors.setEnabled(connected);
        clearErrors.setEnabled(connected);
    }

    private void addTile(Pid pid) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(8), dp(12), dp(8), dp(12));
        tile.setBackgroundColor(Color.rgb(34, 38, 46));
        tile.addView(text(pid.label, 13, Color.LTGRAY));
        TextView value = text("--", 34, Color.rgb(90, 220, 160));
        tile.addView(value);
        tile.addView(text(pid.unit, 12, Color.GRAY));
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        p.width = 0;
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        grid.addView(tile, p);
        values.put(pid, value);
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(click);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
