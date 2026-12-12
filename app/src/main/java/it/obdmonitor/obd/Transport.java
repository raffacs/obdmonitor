package it.obdmonitor.obd;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Canale di comunicazione con l'adattatore (Bluetooth classico, BLE o demo). */
public interface Transport extends Closeable {
    void open() throws IOException;
    InputStream in() throws IOException;
    OutputStream out() throws IOException;
}
