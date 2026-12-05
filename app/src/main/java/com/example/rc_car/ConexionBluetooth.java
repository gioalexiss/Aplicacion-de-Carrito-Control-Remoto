package com.example.rc_car;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.UUID;

/** Conexión Bluetooth LE (GATT) con el carro. */
public class ConexionBluetooth {

    public enum Estado { DESCONECTADO, CONECTANDO, CONECTADO }

    public interface Listener {
        void onEstadoCambiado(Estado estado, boolean conexionPerdida, boolean falloAlConectar);

        void onLineaRecibida(String linea);
    }

    private static final String TAG = "ConexionBluetooth";

    public static final UUID UUID_SERVICIO = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b");
    private static final UUID UUID_COMANDOS = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8");
    private static final UUID UUID_DISTANCIA = UUID.fromString("1c95d5e3-d8f7-413a-bf3d-7a2e5d7be87e");
    private static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final char CMD_ALTO = 'S';

    private static final long TIEMPO_MAXIMO_CONEXION_MS = 15000;
    private static final long TIEMPO_MAXIMO_ESCRITURA_MS = 500;
    private static final long ESPERA_REINTENTO_ESCRITURA_MS = 20;
    private static final long ESPERA_ANTES_DE_CERRAR_MS = 150;
    private static final int MAXIMO_COMANDOS_EN_COLA = 8;

    private final Context contexto;
    private final Handler handlerPrincipal = new Handler(Looper.getMainLooper());
    private final Handler handlerCierre = new Handler(Looper.getMainLooper());

    private int sesionActual = 0;
    private Listener listener;
    private volatile Estado estado = Estado.DESCONECTADO;

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic caracteristicaComandos;

    private final ArrayDeque<Character> colaComandos = new ArrayDeque<>();
    private boolean escrituraEnCurso = false;
    private long inicioEscrituraMs = 0;

    private final Runnable tareaTiempoConexionAgotado = () -> {
        if (estado == Estado.CONECTANDO) {
            Log.w(TAG, "Tiempo de conexión agotado");
            terminarSesion(sesionActual, false, true);
        }
    };

    private final Runnable tareaEscribirSiguiente = this::escribirSiguiente;

    public ConexionBluetooth(@NonNull Context contexto, Listener listener) {
        this.contexto = contexto.getApplicationContext();
        this.listener = listener;
    }

    public Estado getEstado() {
        return estado;
    }

    public boolean estaConectado() {
        return estado == Estado.CONECTADO;
    }

    public void conectar(final BluetoothDevice dispositivo) {
        if (!enHiloPrincipal()) {
            handlerPrincipal.post(() -> conectar(dispositivo));
            return;
        }
        cerrarGatt(false);
        final int miSesion = ++sesionActual;
        cambiarEstado(Estado.CONECTANDO, false, false);

        BluetoothGatt nuevo = null;
        try {
            nuevo = abrirGatt(dispositivo, new CallbackGatt(miSesion));
        } catch (SecurityException e) {
            Log.e(TAG, "Sin permiso BLUETOOTH_CONNECT", e);
        }
        if (nuevo == null) {
            terminarSesion(miSesion, false, true);
            return;
        }
        gatt = nuevo;
        handlerPrincipal.postDelayed(tareaTiempoConexionAgotado, TIEMPO_MAXIMO_CONEXION_MS);
    }

    @SuppressLint("MissingPermission")
    private BluetoothGatt abrirGatt(BluetoothDevice dispositivo, BluetoothGattCallback callback) {
        return dispositivo.connectGatt(contexto, false, callback, BluetoothDevice.TRANSPORT_LE);
    }

    private class CallbackGatt extends BluetoothGattCallback {
        private final int miSesion;

        CallbackGatt(int miSesion) {
            this.miSesion = miSesion;
        }

        private void enPrincipal(final BluetoothGatt g, final Runnable accion) {
            handlerPrincipal.post(() -> {
                if (sesionActual == miSesion && gatt == g) {
                    accion.run();
                }
            });
        }

        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            enPrincipal(g, () -> alCambiarConexion(miSesion, status, newState));
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            enPrincipal(g, () -> alDescubrirServicios(miSesion, status));
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            enPrincipal(g, () -> alActivarNotificaciones(status));
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            enPrincipal(g, () -> alTerminarEscritura(status));
        }

        @Override
        public void onCharacteristicChanged(@NonNull BluetoothGatt g,
                                            @NonNull BluetoothGattCharacteristic c,
                                            @NonNull byte[] valor) {
            recibirNotificacion(g, c, valor);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                recibirNotificacion(g, c, c.getValue());
            }
        }

        private void recibirNotificacion(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] valor) {
            if (valor == null || !UUID_DISTANCIA.equals(c.getUuid())) {
                return;
            }
            final String texto = new String(valor, StandardCharsets.US_ASCII).trim();
            if (texto.isEmpty()) {
                return;
            }
            enPrincipal(g, () -> {
                Listener l = listener;
                if (l != null && estado == Estado.CONECTADO) {
                    l.onLineaRecibida(texto);
                }
            });
        }
    }

    @SuppressLint("MissingPermission")
    private void alCambiarConexion(int miSesion, int status, int newState) {
        if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
            if (estado != Estado.CONECTANDO) {
                return;
            }
            try {
                gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                if (!gatt.discoverServices()) {
                    Log.e(TAG, "discoverServices() no arrancó");
                    terminarSesion(miSesion, false, true);
                }
            } catch (SecurityException e) {
                Log.e(TAG, "Sin permiso BLUETOOTH_CONNECT", e);
                terminarSesion(miSesion, false, true);
            }
            return;
        }

        Log.w(TAG, "Conexión terminada: status=" + status + " newState=" + newState);
        boolean estabaConectado = estado == Estado.CONECTADO;
        terminarSesion(miSesion, estabaConectado, !estabaConectado);
    }

    private void alDescubrirServicios(int miSesion, int status) {
        if (estado != Estado.CONECTANDO) {
            return;
        }
        BluetoothGattService servicio = (status == BluetoothGatt.GATT_SUCCESS)
                ? gatt.getService(UUID_SERVICIO) : null;
        BluetoothGattCharacteristic comandos = (servicio != null)
                ? servicio.getCharacteristic(UUID_COMANDOS) : null;
        if (comandos == null) {
            Log.e(TAG, "El dispositivo no tiene el servicio/característica del carro (status=" + status + ")");
            terminarSesion(miSesion, false, true);
            return;
        }
        caracteristicaComandos = comandos;

        BluetoothGattCharacteristic distancia = servicio.getCharacteristic(UUID_DISTANCIA);
        if (distancia == null || !activarNotificaciones(distancia)) {
            Log.w(TAG, "No se activaron las notificaciones de distancia");
            marcarConectado();
        }
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private boolean activarNotificaciones(BluetoothGattCharacteristic distancia) {
        BluetoothGattDescriptor cccd = distancia.getDescriptor(UUID_CCCD);
        if (cccd == null) {
            return false;
        }
        try {
            if (!gatt.setCharacteristicNotification(distancia, true)) {
                return false;
            }
            byte[] valor = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return gatt.writeDescriptor(cccd, valor) == BluetoothStatusCodes.SUCCESS;
            }
            cccd.setValue(valor);
            return gatt.writeDescriptor(cccd);
        } catch (SecurityException e) {
            Log.e(TAG, "Sin permiso BLUETOOTH_CONNECT", e);
            return false;
        }
    }

    private void alActivarNotificaciones(int status) {
        if (estado != Estado.CONECTANDO) {
            return;
        }
        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "Escribir el CCCD falló: status=" + status);
        }
        marcarConectado();
    }

    private void marcarConectado() {
        handlerPrincipal.removeCallbacks(tareaTiempoConexionAgotado);
        colaComandos.clear();
        escrituraEnCurso = false;
        cambiarEstado(Estado.CONECTADO, false, false);
    }

    public void enviar(final char comando) {
        if (!enHiloPrincipal()) {
            handlerPrincipal.post(() -> enviar(comando));
            return;
        }
        if (estado != Estado.CONECTADO || caracteristicaComandos == null) {
            return;
        }
        encolar(comando);
        escribirSiguiente();
    }

    private void encolar(char comando) {
        Character ultimo = colaComandos.peekLast();
        if (ultimo != null) {
            if (ultimo == comando) {
                return;
            }
            if (esMovimiento(ultimo) && esMovimiento(comando)) {
                colaComandos.pollLast();
            }
        }
        if (colaComandos.size() >= MAXIMO_COMANDOS_EN_COLA) {
            Log.w(TAG, "Cola de comandos llena; se descarta '" + comando + "'");
            return;
        }
        colaComandos.addLast(comando);
    }

    private static boolean esMovimiento(char c) {
        return c == 'F' || c == 'B' || c == 'L' || c == 'R';
    }

    private void escribirSiguiente() {
        handlerPrincipal.removeCallbacks(tareaEscribirSiguiente);
        if (gatt == null || caracteristicaComandos == null || colaComandos.isEmpty()) {
            return;
        }
        if (escrituraEnCurso) {
            if (SystemClock.elapsedRealtime() - inicioEscrituraMs < TIEMPO_MAXIMO_ESCRITURA_MS) {
                return;
            }
            Log.w(TAG, "La escritura anterior no se confirmó; se continúa");
            escrituraEnCurso = false;
        }

        char comando = colaComandos.peekFirst();
        if (escribirComando(gatt, caracteristicaComandos, comando)) {
            colaComandos.pollFirst();
            escrituraEnCurso = true;
            inicioEscrituraMs = SystemClock.elapsedRealtime();
            handlerPrincipal.postDelayed(tareaEscribirSiguiente, TIEMPO_MAXIMO_ESCRITURA_MS + 50);
        } else {
            handlerPrincipal.postDelayed(tareaEscribirSiguiente, ESPERA_REINTENTO_ESCRITURA_MS);
        }
    }

    private void alTerminarEscritura(int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "Escritura de comando con status=" + status);
        }
        escrituraEnCurso = false;
        escribirSiguiente();
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private static boolean escribirComando(BluetoothGatt g, BluetoothGattCharacteristic c, char comando) {
        byte[] valor = {(byte) comando};
        int tipo = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return g.writeCharacteristic(c, valor, tipo) == BluetoothStatusCodes.SUCCESS;
            }
            c.setWriteType(tipo);
            c.setValue(valor);
            return g.writeCharacteristic(c);
        } catch (SecurityException e) {
            Log.e(TAG, "Sin permiso BLUETOOTH_CONNECT", e);
            return false;
        }
    }

    public void desconectar() {
        if (!enHiloPrincipal()) {
            handlerPrincipal.post(this::desconectar);
            return;
        }
        sesionActual++;
        cerrarGatt(true);
        cambiarEstado(Estado.DESCONECTADO, false, false);
    }

    public void liberar() {
        if (!enHiloPrincipal()) {
            handlerPrincipal.post(this::liberar);
            return;
        }
        listener = null;
        desconectar();
        handlerPrincipal.removeCallbacksAndMessages(null);
    }

    private void terminarSesion(int miSesion, boolean conexionPerdida, boolean falloAlConectar) {
        if (sesionActual != miSesion) {
            return;
        }
        sesionActual++;
        cerrarGatt(false);
        cambiarEstado(Estado.DESCONECTADO, conexionPerdida, falloAlConectar);
    }

    @SuppressLint("MissingPermission")
    private void cerrarGatt(boolean enviarAlto) {
        handlerPrincipal.removeCallbacks(tareaTiempoConexionAgotado);
        handlerPrincipal.removeCallbacks(tareaEscribirSiguiente);
        colaComandos.clear();
        escrituraEnCurso = false;

        final BluetoothGatt viejo = gatt;
        final BluetoothGattCharacteristic comandos = caracteristicaComandos;
        final boolean estabaListo = estado == Estado.CONECTADO && comandos != null;
        gatt = null;
        caracteristicaComandos = null;
        if (viejo == null) {
            return;
        }

        if (enviarAlto && estabaListo) {
            if (!escribirComando(viejo, comandos, CMD_ALTO)) {
                handlerCierre.postDelayed(() -> escribirComando(viejo, comandos, CMD_ALTO),
                        ESPERA_REINTENTO_ESCRITURA_MS * 2);
            }
            handlerCierre.postDelayed(() -> cerrarSilencioso(viejo), ESPERA_ANTES_DE_CERRAR_MS);
        } else {
            cerrarSilencioso(viejo);
        }
    }

    @SuppressLint("MissingPermission")
    private static void cerrarSilencioso(BluetoothGatt g) {
        try {
            g.disconnect();
        } catch (SecurityException e) {
        }
        try {
            g.close();
        } catch (SecurityException e) {
            Log.w(TAG, "No se pudo cerrar el GATT", e);
        }
    }

    private void cambiarEstado(final Estado nuevoEstado, final boolean conexionPerdida,
                               final boolean falloAlConectar) {
        estado = nuevoEstado;
        handlerPrincipal.post(() -> {
            Listener l = listener;
            if (l != null) {
                l.onEstadoCambiado(nuevoEstado, conexionPerdida, falloAlConectar);
            }
        });
    }

    private static boolean enHiloPrincipal() {
        return Looper.myLooper() == Looper.getMainLooper();
    }
}
