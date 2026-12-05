package com.example.rc_car;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;

/** Lee el video MJPEG de la ESP32-CAM. */
public class LectorMjpeg {

    public enum EstadoVideo { DETENIDO, CONECTANDO, REPRODUCIENDO, ERROR }

    public interface Listener {
        void onFotograma(Bitmap cuadro);

        void onEstadoVideo(EstadoVideo estado);
    }

    private static final String TAG = "LectorMjpeg";
    private static final int TIEMPO_CONEXION_MS = 4000;
    private static final int TIEMPO_LECTURA_MS = 5000;
    private static final int TAMANO_MAXIMO_JPEG = 2 * 1024 * 1024;

    private final Handler handlerPrincipal = new Handler(Looper.getMainLooper());
    private final AtomicInteger sesionActual = new AtomicInteger(0);
    private volatile Listener listener;

    private Thread hiloLectura;
    private volatile HttpURLConnection conexionActual;
    private volatile byte[] ultimoJpeg;
    private volatile EstadoVideo estado = EstadoVideo.DETENIDO;

    public LectorMjpeg(Listener listener) {
        this.listener = listener;
    }

    public EstadoVideo getEstado() {
        return estado;
    }

    public boolean estaReproduciendo() {
        return estado == EstadoVideo.REPRODUCIENDO;
    }

    public byte[] getUltimoJpeg() {
        return ultimoJpeg;
    }

    public synchronized void iniciar(final String direccion, final Network red) {
        detenerInterno();
        final int miSesion = sesionActual.incrementAndGet();
        cambiarEstado(EstadoVideo.CONECTANDO, miSesion);
        hiloLectura = new Thread(() -> leerStream(direccion, red, miSesion), "Video-MJPEG");
        hiloLectura.start();
    }

    public synchronized void detener() {
        detenerInterno();
        int miSesion = sesionActual.incrementAndGet();
        cambiarEstado(EstadoVideo.DETENIDO, miSesion);
    }

    public void liberar() {
        listener = null;
        detener();
        handlerPrincipal.removeCallbacksAndMessages(null);
    }

    private synchronized void detenerInterno() {
        HttpURLConnection conexion = conexionActual;
        conexionActual = null;
        if (hiloLectura != null) {
            hiloLectura.interrupt();
            hiloLectura = null;
        }
        if (conexion != null) {
            new Thread(conexion::disconnect, "Video-Cierre").start();
        }
        ultimoJpeg = null;
    }

    private void leerStream(String direccion, Network red, int miSesion) {
        HttpURLConnection conexion = null;
        try {
            URL url = new URL(direccion);
            conexion = (HttpURLConnection) (red != null ? red.openConnection(url) : url.openConnection());
            conexion.setConnectTimeout(TIEMPO_CONEXION_MS);
            conexion.setReadTimeout(TIEMPO_LECTURA_MS);
            conexion.setUseCaches(false);
            synchronized (this) {
                if (sesionActual.get() != miSesion) {
                    conexion.disconnect();
                    return;
                }
                conexionActual = conexion;
            }

            int codigo = conexion.getResponseCode();
            if (codigo != HttpURLConnection.HTTP_OK) {
                throw new IOException("La cámara respondió HTTP " + codigo);
            }
            extraerFotogramas(conexion.getInputStream(), miSesion);
        } catch (IOException | RuntimeException e) {
            if (sesionActual.get() == miSesion) {
                Log.w(TAG, "El video se cortó", e);
                cambiarEstado(EstadoVideo.ERROR, miSesion);
            }
        } finally {
            if (conexion != null) {
                conexion.disconnect();
            }
        }
    }

    private void extraerFotogramas(InputStream entrada, int miSesion) throws IOException {
        byte[] trozo = new byte[16 * 1024];
        ByteArrayOutputStream jpegActual = new ByteArrayOutputStream(64 * 1024);
        boolean dentroDeJpeg = false;
        int byteAnterior = -1;
        boolean primerCuadro = true;

        while (sesionActual.get() == miSesion && !Thread.currentThread().isInterrupted()) {
            int leidos = entrada.read(trozo);
            if (leidos < 0) {
                throw new IOException("La cámara cerró el stream");
            }
            for (int i = 0; i < leidos; i++) {
                int b = trozo[i] & 0xFF;
                if (!dentroDeJpeg) {
                    if (byteAnterior == 0xFF && b == 0xD8) {
                        dentroDeJpeg = true;
                        jpegActual.reset();
                        jpegActual.write(0xFF);
                        jpegActual.write(0xD8);
                    }
                    byteAnterior = b;
                    continue;
                }

                jpegActual.write(b);
                if (byteAnterior == 0xFF && b == 0xD9) {
                    dentroDeJpeg = false;
                    byteAnterior = -1;
                    byte[] jpeg = jpegActual.toByteArray();
                    if (entregarFotograma(jpeg, miSesion) && primerCuadro) {
                        primerCuadro = false;
                        cambiarEstado(EstadoVideo.REPRODUCIENDO, miSesion);
                    }
                    continue;
                }
                if (jpegActual.size() > TAMANO_MAXIMO_JPEG) {
                    dentroDeJpeg = false;
                }
                byteAnterior = b;
            }
        }
    }

    private boolean entregarFotograma(byte[] jpeg, int miSesion) {
        Bitmap cuadro = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (cuadro == null) {
            return false;
        }
        ultimoJpeg = jpeg;
        Listener l = listener;
        if (l != null && sesionActual.get() == miSesion) {
            l.onFotograma(cuadro);
        }
        return true;
    }

    private void cambiarEstado(final EstadoVideo nuevoEstado, final int miSesion) {
        if (sesionActual.get() != miSesion) {
            return;
        }
        estado = nuevoEstado;
        handlerPrincipal.post(() -> {
            Listener l = listener;
            if (l != null && sesionActual.get() == miSesion) {
                l.onEstadoVideo(nuevoEstado);
            }
        });
    }
}
