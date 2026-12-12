package it.obdmonitor;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

import it.obdmonitor.obd.Transport;

/** Bluetooth classico (profilo seriale SPP): la maggior parte degli ELM327 per Android. */
@SuppressLint("MissingPermission")
final class ClassicTransport implements Transport {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final BluetoothDevice device;
    private volatile BluetoothSocket socket;
    private volatile boolean closed;

    ClassicTransport(BluetoothDevice device) {
        this.device = device;
    }

    @Override public void open() throws IOException {
        closed = false;                                  // si può riaprire
        try {
            connect(device.createRfcommSocketToServiceRecord(SPP));
        } catch (IOException first) {
            if (closed) throw first;
            socket.close();
            // alcuni cloni accettano solo la connessione non autenticata
            connect(device.createInsecureRfcommSocketToServiceRecord(SPP));
        }
    }

    private void connect(BluetoothSocket s) throws IOException {
        socket = s;
        if (closed) throw new IOException("Annullato");
        s.connect();
    }

    @Override public InputStream in() throws IOException {
        return socket.getInputStream();
    }

    @Override public OutputStream out() throws IOException {
        return socket.getOutputStream();
    }

    @Override public void close() throws IOException {
        closed = true;
        if (socket != null) socket.close();
    }
}
