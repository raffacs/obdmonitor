package it.obdmonitor;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.GridLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.io.File;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import it.obdmonitor.obd.AnomalyDetector;
import it.obdmonitor.obd.AnomalyLog;
import it.obdmonitor.obd.DemoTransport;
import it.obdmonitor.obd.Pid;
import it.obdmonitor.obd.Session;
import it.obdmonitor.obd.Transport;

@SuppressLint("MissingPermission")
public class MainActivity extends AppCompatActivity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** Dopo una lettura mancata il tile tiene l'ultimo valore, in grigio, per questo tempo. */
    private static final long STALE_MS = 3000;
    private static final float STALE_ALPHA = 0.4f;

    private final Map<Pid, TextView> values = new EnumMap<>(Pid.class);
    private final Map<Pid, Long> lastValid = new EnumMap<>(Pid.class);
    private String lastReport = "";             // diagnostica dell'ultimo collegamento chiuso
    private Session session;
    private MaterialButton connect, readErrors, clearErrors;
    private TextView status, voltage;
    private GridLayout grid;
    private AnomalyLog log;
    private AnomalyDetector detector;
    private ArrayAdapter<String> logAdapter;
    private TabLayout tabs;
    private boolean demo;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        setContentView(R.layout.activity_main);
        connect = findViewById(R.id.connect);
        readErrors = findViewById(R.id.read_errors);
        clearErrors = findViewById(R.id.clear_errors);
        status = findViewById(R.id.status);
        voltage = findViewById(R.id.voltage);
        grid = findViewById(R.id.grid);

        connect.setOnClickListener(v -> {
            if (session == null) chooseDevice();
            else session.shutdown();
        });
        readErrors.setOnClickListener(v -> {
            if (session == null) return;
            status.setText("Lettura errori...");
            session.requestDtcs();
        });
        clearErrors.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("Cancellare gli errori?")
                .setMessage("Spegne la spia motore e azzera anche i dati di autodiagnosi (utili per la "
                        + "revisione). Fallo a motore spento, con il quadro acceso, e annota prima i codici.")
                .setPositiveButton("Cancella", (d, w) -> { if (session != null) session.requestClear(); })
                .setNegativeButton("Annulla", null)
                .show());
        setConnected(false);
        setupLog();
    }

    // ---------- registro anomalie ----------

    private void setupLog() {
        log = new AnomalyLog(new File(getFilesDir(), "anomalie.txt"));
        logAdapter = new ArrayAdapter<>(this, R.layout.log_item, log.entries());
        ListView list = findViewById(R.id.log_list);
        list.setAdapter(logAdapter);
        list.setEmptyView(findViewById(R.id.log_empty));
        tabs = findViewById(R.id.tabs);
        View data = findViewById(R.id.data_panel);
        View panel = findViewById(R.id.log_panel);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                data.setVisibility(tab.getPosition() == 0 ? View.VISIBLE : View.GONE);
                panel.setVisibility(tab.getPosition() == 1 ? View.VISIBLE : View.GONE);
            }

            @Override public void onTabUnselected(TabLayout.Tab tab) { }
            @Override public void onTabReselected(TabLayout.Tab tab) { }
        });
        findViewById(R.id.share_log).setOnClickListener(v -> {
            if (log.entries().isEmpty()) return;
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Anomalie OBD Monitor")
                    .putExtra(Intent.EXTRA_TEXT, String.join("\n\n", log.entries()));
            startActivity(Intent.createChooser(send, "Condividi il registro"));
        });
        findViewById(R.id.share_diag).setOnClickListener(v -> {
            String report = session != null ? session.diagnostics() : lastReport;
            if (report.isEmpty()) {
                status.setText("Nessuna diagnostica: collegati prima all'adattatore");
                return;
            }
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Diagnostica OBD Monitor")
                    .putExtra(Intent.EXTRA_TEXT, "Telefono: " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                            + "\n\n" + report);
            startActivity(Intent.createChooser(send, "Condividi la diagnostica"));
        });
        findViewById(R.id.clear_log).setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("Svuotare il registro?")
                .setMessage("Le anomalie registrate vengono eliminate. I codici guasto in centralina restano.")
                .setPositiveButton("Svuota", (d, w) -> {
                    log.clear();
                    refreshLog();
                })
                .setNegativeButton("Annulla", null)
                .show());
        refreshLog();
    }

    private void record(String message) {
        if (message == null) return;
        log.add(System.currentTimeMillis(), demo ? "[DEMO] " + message : message);
        refreshLog();
    }

    private void refreshLog() {
        logAdapter.notifyDataSetChanged();
        int n = log.entries().size();
        tabs.getTabAt(1).setText(n == 0 ? "Anomalie" : "Anomalie (" + n + ")");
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
        super.onRequestPermissionsResult(code, permissions, results);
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
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setItems(names.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .show();
    }

    // ---------- sessione ----------

    private void start(Transport transport) {
        if (session != null) return;
        grid.removeAllViews();
        values.clear();
        lastValid.clear();
        detector = new AnomalyDetector();
        demo = transport instanceof DemoTransport;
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
                    record(detector.check(pid, value));
                    showValue(pid, value);
                });
            }

            @Override public void onVoltage(String volts) {
                ui.post(() -> {
                    voltage.setText(volts);
                    record(detector.checkVoltage(volts));
                });
            }

            @Override public void onDtcs(List<String> stored, List<String> pending) {
                ui.post(() -> {
                    status.setText("Connesso");
                    if (!stored.isEmpty()) record("Codici guasto memorizzati: " + list(stored));
                    if (!pending.isEmpty()) record("Codici guasto in attesa: " + list(pending));
                    if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(MainActivity.this)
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
                    String trace = session == null ? "" : session.trace();
                    if (session != null) lastReport = session.diagnostics();
                    if (error != null) showFailure(error, trace);
                    session = null;
                    setConnected(false);
                    voltage.setText("--");
                    connect.setText("Connetti");
                    status.setText(error == null ? "Non connesso" : "Errore: " + error);
                });
            }
        });
        connect.setText("Disconnetti");
        session.start();
    }

    /** Una lettura mancata non svuota subito il tile: tiene l'ultimo valore, in grigio, per STALE_MS. */
    private void showValue(Pid pid, Double value) {
        TextView v = values.get(pid);
        if (v == null) return;
        long now = SystemClock.elapsedRealtime();
        if (value != null) {
            v.setText(String.format(Locale.getDefault(), "%." + pid.decimals + "f", value));
            v.setAlpha(1f);
            lastValid.put(pid, now);
            return;
        }
        Long last = lastValid.get(pid);
        if (last != null && now - last <= STALE_MS) {
            v.setAlpha(STALE_ALPHA);
        } else {
            v.setText("--");
            v.setAlpha(1f);
        }
    }

    private void showFailure(String error, String trace) {
        if (isFinishing() || isDestroyed()) return;
        String report = "Errore: " + error + "\nTelefono: " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                + "\n\n" + (trace.isEmpty() ? "Nessuna comunicazione con l'adattatore." : trace);
        new MaterialAlertDialogBuilder(this)
                .setTitle("Collegamento interrotto")
                .setMessage(report + "\n\nControlla: quadro acceso (meglio a motore avviato), adattatore inserito "
                        + "bene, nessun'altra app OBD aperta.")
                .setPositiveButton("Condividi dettagli", (d, w) -> startActivity(Intent.createChooser(
                        new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report),
                        "Condividi i dettagli")))
                .setNegativeButton("Chiudi", null)
                .show();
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
        View tile = getLayoutInflater().inflate(R.layout.tile, grid, false);
        ((TextView) tile.findViewById(R.id.label)).setText(pid.label);
        ((TextView) tile.findViewById(R.id.unit)).setText(pid.unit);
        GridLayout.LayoutParams p = new GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        p.width = 0;
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        grid.addView(tile, p);
        values.put(pid, tile.findViewById(R.id.value));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
