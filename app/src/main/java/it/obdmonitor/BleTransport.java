package it.obdmonitor;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import it.obdmonitor.obd.Transport;

/** Adattatori ELM327 Bluetooth Low Energy (BLE). */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class BleTransport implements Transport {
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    /** Servizi "seriali" usati dagli adattatori più diffusi. */
    private static final String[] SERVICES = {"0000fff0", "0000ffe0", "000018f0"};

    private final Context context;
    private final BluetoothDevice device;
    private final ConcurrentLinkedQueue<Byte> received = new ConcurrentLinkedQueue<>();
    private final Semaphore ready = new Semaphore(0);
    private final Semaphore written = new Semaphore(0);
    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic writer;
    private volatile String failure;
    private volatile boolean connected;

    BleTransport(Context context, BluetoothDevice device) {
        this.context = context;
        this.device = device;
    }

    @Override public void open() throws IOException {
        failure = null;                                  // si può riaprire
        ready.drainPermits();
        written.drainPermits();
        received.clear();
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
        await(ready, "Connessione BLE scaduta");
        if (failure != null) throw new IOException(failure);
    }

    private static void await(Semaphore s, String message) throws IOException {
        try {
            if (!s.tryAcquire(15, TimeUnit.SECONDS)) throw new IOException(message);
        } catch (InterruptedException e) {
            throw new IOException("Interrotto");
        }
    }

    private void fail(String message) {
        failure = message;
        ready.release();
        written.release();
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED) {
                connected = true;
                g.discoverServices();
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false;
                fail("Adattatore disconnesso (codice " + status + ")");
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            for (String prefix : SERVICES) {
                for (BluetoothGattService service : g.getServices()) {
                    if (service.getUuid().toString().startsWith(prefix) && use(g, service)) return;
                }
            }
            fail("Adattatore BLE non riconosciuto");
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) failure = "Notifiche BLE rifiutate";
            ready.release();
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) failure = "Invio BLE fallito";
            written.release();
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            for (byte b : c.getValue()) received.add(b);
        }
    };

    private boolean use(BluetoothGatt g, BluetoothGattService service) {
        BluetoothGattCharacteristic notify = null;
        BluetoothGattCharacteristic write = null;
        int notifyBits = BluetoothGattCharacteristic.PROPERTY_NOTIFY
                | BluetoothGattCharacteristic.PROPERTY_INDICATE;
        int writeBits = BluetoothGattCharacteristic.PROPERTY_WRITE
                | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE;
        for (BluetoothGattCharacteristic c : service.getCharacteristics()) {
            if (notify == null && (c.getProperties() & notifyBits) != 0) notify = c;
            if (write == null && (c.getProperties() & writeBits) != 0) write = c;
        }
        if (notify == null || write == null) return false;
        BluetoothGattDescriptor d = notify.getDescriptor(CCCD);
        if (d == null) return false;
        writer = write;
        g.setCharacteristicNotification(notify, true);
        boolean indicate = (notify.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
        d.setValue(indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        if (!g.writeDescriptor(d)) fail("Notifiche BLE non attivate");
        return true;
    }

    @Override public InputStream in() {
        return new InputStream() {
            @Override public int available() throws IOException {
                if (!connected && received.isEmpty()) throw new IOException("Adattatore disconnesso");
                return received.size();
            }

            @Override public int read() {
                Byte b = received.poll();
                return b == null ? -1 : b & 0xFF;
            }
        };
    }

    @Override public OutputStream out() {
        return new OutputStream() {
            @Override public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override public void write(byte[] data, int off, int len) throws IOException {
                for (int i = off; i < off + len; i += 20) {      // limite di un pacchetto BLE
                    written.drainPermits();
                    writer.setValue(Arrays.copyOfRange(data, i, Math.min(i + 20, off + len)));
                    if (!gatt.writeCharacteristic(writer)) throw new IOException("Invio BLE fallito");
                    await(written, "Invio BLE scaduto");
                    if (failure != null) throw new IOException(failure);
                }
            }
        };
    }

    @Override public void close() {
        connected = false;
        fail("Chiuso");
        BluetoothGatt g = gatt;
        if (g != null) {
            g.disconnect();
            g.close();
        }
    }
}
