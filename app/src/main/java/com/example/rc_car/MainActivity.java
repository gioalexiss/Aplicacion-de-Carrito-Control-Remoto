package com.example.rc_car;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.provider.MediaStore;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.location.LocationManagerCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButtonToggleGroup;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RC Car UPIIZ - App de control.
 *
 * Equipo:
 *  - Giovanni Alexis Rodríguez González
 *  - Luis Eduardo Jaime Carrillo
 *  - Esaú Flores Reyes
 */
public class MainActivity extends AppCompatActivity
        implements ConexionBluetooth.Listener, LectorMjpeg.Listener, GrabadorVideo.Listener {

    private static final String TAG = "MainActivity";

    private static final char CMD_ADELANTE = 'F';
    private static final char CMD_ATRAS = 'B';
    private static final char CMD_IZQUIERDA = 'L';
    private static final char CMD_DERECHA = 'R';
    private static final char CMD_ALTO = 'S';
    private static final char CMD_VELOCIDAD_LENTA = '1';
    private static final char CMD_VELOCIDAD_NORMAL = '2';
    private static final char CMD_VELOCIDAD_TURBO = '3';
    private static final char SIN_COMANDO = 0;

    private static final long INTERVALO_REPETICION_MS = 100;

    private static final String NOMBRE_CARRO = "RC Car UPIIZ";
    private static final long TIEMPO_MAXIMO_ESCANEO_MS = 10000;
    private static final int MAX_INTENTOS_RECONEXION = 3;
    private static final long ESPERA_ENTRE_INTENTOS_MS = 2000;

    private static final String PREFIJO_DISTANCIA = "D:";
    private static final int DISTANCIA_PELIGRO_CM = 25;
    private static final long TIEMPO_DISTANCIA_VENCIDA_MS = 1000;

    private static final String URL_VIDEO = "http://192.168.4.1:81/stream";
    private static final String URL_FOTO = "http://192.168.4.1/capture";
    private static final String CARPETA = "RC_Car";
    private static final int TIEMPO_CONEXION_HTTP_MS = 3000;
    private static final int TIEMPO_LECTURA_HTTP_MS = 8000;

    private static final int ACCION_NINGUNA = 0;
    private static final int ACCION_FOTO = 1;
    private static final int ACCION_GRABAR = 2;

    private Button botonConectar;
    private TextView textoEstado;
    private MaterialButtonToggleGroup grupoVelocidad;
    private Button botonAdelante, botonAtras, botonIzquierda, botonDerecha, botonAlto;
    private ImageView imagenVideo;
    private TextView textoSinVideo, textoDistancia, textoObstaculo, textoGrabando;
    private Button botonRecargarVideo, botonFoto, botonGrabar;

    private BluetoothAdapter adaptadorBluetooth;
    private ConexionBluetooth conexion;
    private BluetoothDevice carro;
    private int intentosReconexionRestantes = 0;
    private boolean reconectarAlVolver = false;
    private BluetoothLeScanner escanerActivo;

    private final Handler handlerPrincipal = new Handler(Looper.getMainLooper());
    private char comandoActivo = SIN_COMANDO;

    private final Runnable tareaRepetirComando = new Runnable() {
        @Override
        public void run() {
            if (comandoActivo != SIN_COMANDO) {
                conexion.enviar(comandoActivo);
                handlerPrincipal.postDelayed(this, INTERVALO_REPETICION_MS);
            }
        }
    };

    private final Runnable tareaReconectar = () -> {
        if (carro != null && conexion.getEstado() == ConexionBluetooth.Estado.DESCONECTADO) {
            conexion.conectar(carro);
        }
    };

    private final ScanCallback callbackEscaneo = new ScanCallback() {
        @Override
        public void onScanResult(int tipoCallback, ScanResult resultado) {
            if (escanerActivo != null && resultado != null && resultado.getDevice() != null) {
                alEncontrarCarro(resultado.getDevice());
            }
        }

        @Override
        public void onBatchScanResults(List<ScanResult> resultados) {
            for (ScanResult resultado : resultados) {
                onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, resultado);
            }
        }

        @Override
        public void onScanFailed(int codigoError) {
            Log.e(TAG, "El escaneo BLE falló: " + codigoError);
            if (escanerActivo != null) {
                detenerEscaneo();
                actualizarInterfazEstado(conexion.getEstado());
                mostrarToast(R.string.msg_error_busqueda, true);
            }
        }
    };

    private final Runnable tareaFinEscaneo = () -> {
        if (escanerActivo != null) {
            detenerEscaneo();
            actualizarInterfazEstado(conexion.getEstado());
            textoEstado.setText(R.string.msg_carro_no_encontrado);
            mostrarToast(R.string.msg_carro_no_encontrado, true);
        }
    };

    private final Runnable tareaDistanciaVencida = () -> mostrarDistancia(null);

    private LectorMjpeg lectorVideo;
    private GrabadorVideo grabador;
    private boolean actividadVisible = false;
    private final AtomicBoolean cuadroPendienteEnPantalla = new AtomicBoolean(false);
    private ConnectivityManager administradorRed;
    private ConnectivityManager.NetworkCallback callbackWifi;
    private volatile Network redWifi;

    private final ExecutorService hiloRed = Executors.newSingleThreadExecutor();
    private boolean descargandoFoto = false;
    private int accionPendiente = ACCION_NINGUNA;

    private final ActivityResultLauncher<String[]> lanzadorPermisoBluetooth =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), r -> {
                if (tienePermisosBluetooth()) {
                    conectarConCarro();
                } else {
                    mostrarToast(R.string.msg_permisos_denegados, true);
                }
            });

    private final ActivityResultLauncher<Intent> lanzadorEncenderBluetooth =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                if (bluetoothEncendido()) {
                    conectarConCarro();
                } else {
                    mostrarToast(R.string.msg_bluetooth_apagado, true);
                }
            });

    private final ActivityResultLauncher<String> lanzadorPermisoAlmacenamiento =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), concedido -> {
                int accion = accionPendiente;
                accionPendiente = ACCION_NINGUNA;
                if (!concedido) {
                    mostrarToast(R.string.msg_permiso_almacenamiento, true);
                } else if (accion == ACCION_FOTO) {
                    descargarFoto();
                } else if (accion == ACCION_GRABAR) {
                    iniciarGrabacion();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets barras = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(barras.left, barras.top, barras.right, barras.bottom);
            return insets;
        });

        enlazarVistas();

        BluetoothManager administradorBt = ContextCompat.getSystemService(this, BluetoothManager.class);
        adaptadorBluetooth = (administradorBt != null) ? administradorBt.getAdapter() : null;
        conexion = new ConexionBluetooth(this, this);
        lectorVideo = new LectorMjpeg(this);
        grabador = new GrabadorVideo(this, CARPETA, this);

        configurarCruceta();
        configurarVelocidad();
        botonConectar.setOnClickListener(v -> alPulsarConectar());
        botonRecargarVideo.setOnClickListener(v -> iniciarVideo());
        botonFoto.setOnClickListener(v -> pedirFoto());
        botonGrabar.setOnClickListener(v -> alPulsarGrabar());

        actualizarInterfazEstado(ConexionBluetooth.Estado.DESCONECTADO);
        mostrarDistancia(null);
        actualizarInterfazVideo(LectorMjpeg.EstadoVideo.DETENIDO);
        actualizarInterfazGrabacion();

        if (adaptadorBluetooth == null) {
            textoEstado.setText(R.string.msg_sin_bluetooth);
            botonConectar.setEnabled(false);
        }
        vigilarWifiDelCarro();
    }

    @Override
    protected void onResume() {
        super.onResume();
        actividadVisible = true;
        iniciarVideo();
        if (reconectarAlVolver && carro != null && tienePermisoBluetooth()) {
            reconectarAlVolver = false;
            conexion.conectar(carro);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        actividadVisible = false;

        // Seguridad: el carro se detiene al salir de la app
        detenerCarro();
        handlerPrincipal.removeCallbacks(tareaReconectar);
        intentosReconexionRestantes = 0;
        if (escanerActivo != null) {
            detenerEscaneo();
            actualizarInterfazEstado(conexion.getEstado());
        }
        if (conexion.getEstado() != ConexionBluetooth.Estado.DESCONECTADO) {
            reconectarAlVolver = conexion.estaConectado();
            conexion.desconectar();
        }

        grabador.detener();
        lectorVideo.detener();
    }

    @Override
    protected void onDestroy() {
        detenerEscaneo();
        handlerPrincipal.removeCallbacksAndMessages(null);
        conexion.liberar();
        lectorVideo.liberar();
        grabador.setListener(null);
        grabador.detener();
        dejarDeVigilarWifi();
        hiloRed.shutdownNow();
        super.onDestroy();
    }

    private void enlazarVistas() {
        botonConectar = findViewById(R.id.botonConectar);
        textoEstado = findViewById(R.id.textoEstado);
        grupoVelocidad = findViewById(R.id.grupoVelocidad);
        botonAdelante = findViewById(R.id.botonAdelante);
        botonAtras = findViewById(R.id.botonAtras);
        botonIzquierda = findViewById(R.id.botonIzquierda);
        botonDerecha = findViewById(R.id.botonDerecha);
        botonAlto = findViewById(R.id.botonAlto);
        imagenVideo = findViewById(R.id.imagenVideo);
        textoSinVideo = findViewById(R.id.textoSinVideo);
        textoDistancia = findViewById(R.id.textoDistancia);
        textoObstaculo = findViewById(R.id.textoObstaculo);
        textoGrabando = findViewById(R.id.textoGrabando);
        botonRecargarVideo = findViewById(R.id.botonRecargarVideo);
        botonFoto = findViewById(R.id.botonFoto);
        botonGrabar = findViewById(R.id.botonGrabar);
    }

    private void configurarCruceta() {
        configurarBotonDireccion(botonAdelante, CMD_ADELANTE);
        configurarBotonDireccion(botonAtras, CMD_ATRAS);
        configurarBotonDireccion(botonIzquierda, CMD_IZQUIERDA);
        configurarBotonDireccion(botonDerecha, CMD_DERECHA);
        botonAlto.setOnClickListener(v -> detenerCarro());
    }

    @SuppressLint("ClickableViewAccessibility")
    private void configurarBotonDireccion(Button boton, final char letra) {
        boton.setOnTouchListener((vista, evento) -> {
            switch (evento.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    vista.setPressed(true);
                    iniciarRepeticion(letra);
                    return true;
                case MotionEvent.ACTION_UP:
                    vista.performClick(); // sin break: sigue como CANCEL
                case MotionEvent.ACTION_CANCEL:
                    vista.setPressed(false);
                    if (comandoActivo == letra) {
                        detenerCarro();
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    private void configurarVelocidad() {
        grupoVelocidad.addOnButtonCheckedListener((grupo, idBoton, marcado) -> {
            if (marcado) {
                conexion.enviar(letraVelocidadSeleccionada());
            }
        });
    }

    private char letraVelocidadSeleccionada() {
        int idMarcado = grupoVelocidad.getCheckedButtonId();
        if (idMarcado == R.id.botonLento) {
            return CMD_VELOCIDAD_LENTA;
        } else if (idMarcado == R.id.botonTurbo) {
            return CMD_VELOCIDAD_TURBO;
        }
        return CMD_VELOCIDAD_NORMAL;
    }

    private void iniciarRepeticion(char letra) {
        handlerPrincipal.removeCallbacks(tareaRepetirComando);
        comandoActivo = letra;
        tareaRepetirComando.run();
    }

    private void detenerCarro() {
        comandoActivo = SIN_COMANDO;
        handlerPrincipal.removeCallbacks(tareaRepetirComando);
        conexion.enviar(CMD_ALTO);
    }

    private void alPulsarConectar() {
        if (escanerActivo != null) {
            detenerEscaneo();
            actualizarInterfazEstado(conexion.getEstado());
        } else if (conexion.getEstado() == ConexionBluetooth.Estado.DESCONECTADO) {
            conectarConCarro();
        } else {
            handlerPrincipal.removeCallbacks(tareaReconectar);
            intentosReconexionRestantes = 0;
            detenerCarro();
            conexion.desconectar();
        }
    }

    private boolean tienePermisoBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return permisoConcedido(Manifest.permission.BLUETOOTH_CONNECT);
        }
        return true;
    }

    private boolean tienePermisosBluetooth() {
        for (String permiso : permisosBluetoothNecesarios()) {
            if (!permisoConcedido(permiso)) {
                return false;
            }
        }
        return true;
    }

    private String[] permisosBluetoothNecesarios() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean permisoConcedido(String permiso) {
        return ContextCompat.checkSelfPermission(this, permiso) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean bluetoothEncendido() {
        return adaptadorBluetooth != null && adaptadorBluetooth.isEnabled();
    }

    private boolean ubicacionNecesariaApagada() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return false;
        }
        LocationManager ubicacion = ContextCompat.getSystemService(this, LocationManager.class);
        return ubicacion != null && !LocationManagerCompat.isLocationEnabled(ubicacion);
    }

    private void conectarConCarro() {
        if (adaptadorBluetooth == null) {
            mostrarToast(R.string.msg_sin_bluetooth, true);
            return;
        }
        if (!tienePermisosBluetooth()) {
            lanzadorPermisoBluetooth.launch(permisosBluetoothNecesarios());
            return;
        }
        if (!bluetoothEncendido()) {
            mostrarToast(R.string.msg_bluetooth_apagado, false);
            lanzadorEncenderBluetooth.launch(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return;
        }
        if (ubicacionNecesariaApagada()) {
            mostrarToast(R.string.msg_activa_ubicacion, true);
            return;
        }
        iniciarEscaneo();
    }

    @SuppressLint("MissingPermission")
    private void iniciarEscaneo() {
        if (escanerActivo != null) {
            return;
        }
        BluetoothLeScanner escaner = adaptadorBluetooth.getBluetoothLeScanner();
        if (escaner == null) {
            mostrarToast(R.string.msg_bluetooth_apagado, true);
            return;
        }
        List<ScanFilter> filtros = new ArrayList<>();
        filtros.add(new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(ConexionBluetooth.UUID_SERVICIO))
                .build());
        filtros.add(new ScanFilter.Builder().setDeviceName(NOMBRE_CARRO).build());
        ScanSettings ajustes = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        try {
            escaner.startScan(filtros, ajustes, callbackEscaneo);
        } catch (SecurityException | IllegalStateException e) {
            Log.e(TAG, "No se pudo iniciar el escaneo BLE", e);
            mostrarToast(R.string.msg_error_busqueda, true);
            return;
        }
        escanerActivo = escaner;
        handlerPrincipal.postDelayed(tareaFinEscaneo, TIEMPO_MAXIMO_ESCANEO_MS);

        textoEstado.setText(R.string.estado_buscando);
        textoEstado.setTextColor(ContextCompat.getColor(this, R.color.estado_conectando));
        botonConectar.setText(R.string.boton_cancelar);
    }

    @SuppressLint("MissingPermission")
    private void detenerEscaneo() {
        handlerPrincipal.removeCallbacks(tareaFinEscaneo);
        BluetoothLeScanner escaner = escanerActivo;
        escanerActivo = null;
        if (escaner == null) {
            return;
        }
        try {
            if (bluetoothEncendido()) {
                escaner.stopScan(callbackEscaneo);
            }
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "No se pudo detener el escaneo BLE", e);
        }
    }

    private void alEncontrarCarro(BluetoothDevice dispositivo) {
        detenerEscaneo();
        Log.d(TAG, "Carro encontrado: " + dispositivo.getAddress());
        carro = dispositivo;
        intentosReconexionRestantes = 0;
        conexion.conectar(carro);
    }

    @Override
    public void onEstadoCambiado(ConexionBluetooth.Estado estado,
                                 boolean conexionPerdida, boolean falloAlConectar) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        actualizarInterfazEstado(estado);

        switch (estado) {
            case CONECTADO:
                intentosReconexionRestantes = 0;
                conexion.enviar(letraVelocidadSeleccionada());
                conexion.enviar(CMD_ALTO);
                break;

            case DESCONECTADO:
                comandoActivo = SIN_COMANDO;
                handlerPrincipal.removeCallbacks(tareaRepetirComando);
                mostrarDistancia(null);

                if (conexionPerdida) {
                    intentosReconexionRestantes = MAX_INTENTOS_RECONEXION;
                }
                if (conexionPerdida || (falloAlConectar && intentosReconexionRestantes > 0)) {
                    programarReconexion();
                } else if (falloAlConectar) {
                    mostrarToast(R.string.msg_no_se_pudo_conectar, true);
                }
                break;

            case CONECTANDO:
            default:
                break;
        }
    }

    private void programarReconexion() {
        if (intentosReconexionRestantes <= 0 || carro == null) {
            textoEstado.setText(R.string.estado_perdida);
            textoEstado.setTextColor(ContextCompat.getColor(this, R.color.estado_desconectado));
            mostrarToast(R.string.msg_reconexion_fallida, true);
            return;
        }
        int numeroIntento = MAX_INTENTOS_RECONEXION - intentosReconexionRestantes + 1;
        intentosReconexionRestantes--;
        textoEstado.setText(getString(R.string.estado_reconectando,
                numeroIntento, MAX_INTENTOS_RECONEXION));
        textoEstado.setTextColor(ContextCompat.getColor(this, R.color.estado_conectando));
        handlerPrincipal.postDelayed(tareaReconectar, ESPERA_ENTRE_INTENTOS_MS);
    }

    @Override
    public void onLineaRecibida(String linea) {
        if (!linea.startsWith(PREFIJO_DISTANCIA)) {
            Log.d(TAG, "Línea desconocida: " + linea);
            return;
        }
        int centimetros;
        try {
            centimetros = Integer.parseInt(linea.substring(PREFIJO_DISTANCIA.length()).trim());
        } catch (NumberFormatException e) {
            Log.w(TAG, "Distancia mal formada: " + linea);
            return;
        }
        mostrarDistancia(centimetros);
        handlerPrincipal.removeCallbacks(tareaDistanciaVencida);
        handlerPrincipal.postDelayed(tareaDistanciaVencida, TIEMPO_DISTANCIA_VENCIDA_MS);
    }

    private void mostrarDistancia(Integer centimetros) {
        if (centimetros == null || centimetros < 0) {
            handlerPrincipal.removeCallbacks(tareaDistanciaVencida);
            textoDistancia.setText(R.string.distancia_sin_lectura);
            textoDistancia.setTextColor(ContextCompat.getColor(this, R.color.texto_distancia));
            textoObstaculo.setVisibility(View.GONE);
            return;
        }
        boolean hayObstaculo = centimetros < DISTANCIA_PELIGRO_CM;
        textoDistancia.setText(getString(R.string.distancia_cm, centimetros));
        textoDistancia.setTextColor(ContextCompat.getColor(this,
                hayObstaculo ? R.color.rojo_obstaculo : R.color.texto_distancia));
        textoObstaculo.setVisibility(hayObstaculo ? View.VISIBLE : View.GONE);
    }

    private void iniciarVideo() {
        if (!actividadVisible) {
            return;
        }
        lectorVideo.iniciar(URL_VIDEO, redWifi);
    }

    @Override
    public void onFotograma(final Bitmap cuadro) {
        grabador.agregarFotograma(cuadro);

        if (cuadroPendienteEnPantalla.compareAndSet(false, true)) {
            handlerPrincipal.post(() -> {
                cuadroPendienteEnPantalla.set(false);
                if (lectorVideo.estaReproduciendo()) {
                    imagenVideo.setImageBitmap(cuadro);
                }
            });
        }
    }

    @Override
    public void onEstadoVideo(LectorMjpeg.EstadoVideo estado) {
        if (isDestroyed()) {
            return;
        }
        actualizarInterfazVideo(estado);
        if (estado == LectorMjpeg.EstadoVideo.ERROR && grabador.estaGrabando()) {
            grabador.detener();
            actualizarInterfazGrabacion();
        }
    }

    private void actualizarInterfazVideo(LectorMjpeg.EstadoVideo estado) {
        boolean reproduciendo = estado == LectorMjpeg.EstadoVideo.REPRODUCIENDO;
        if (!reproduciendo) {
            imagenVideo.setImageDrawable(null);
        }
        textoSinVideo.setVisibility(reproduciendo ? View.GONE : View.VISIBLE);
        switch (estado) {
            case CONECTANDO:
                textoSinVideo.setText(R.string.video_conectando);
                break;
            case ERROR:
                textoSinVideo.setText(R.string.video_error);
                break;
            case DETENIDO:
            default:
                textoSinVideo.setText(R.string.video_instrucciones);
                break;
        }
    }

    // El Wi-Fi del carro no tiene internet: se ata la app a esa red
    private void vigilarWifiDelCarro() {
        final ConnectivityManager administrador =
                ContextCompat.getSystemService(this, ConnectivityManager.class);
        if (administrador == null) {
            return;
        }
        administradorRed = administrador;

        NetworkRequest solicitud = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();

        callbackWifi = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                redWifi = network;
                administrador.bindProcessToNetwork(network);
                Log.d(TAG, "App atada a la red Wi-Fi " + network);
                handlerPrincipal.post(() -> iniciarVideo());
            }

            @Override
            public void onLost(@NonNull Network network) {
                if (network.equals(redWifi)) {
                    redWifi = null;
                    administrador.bindProcessToNetwork(null);
                    Log.d(TAG, "Se perdió la red Wi-Fi " + network);
                }
            }
        };
        try {
            administrador.registerNetworkCallback(solicitud, callbackWifi);
        } catch (RuntimeException e) {
            Log.e(TAG, "No se pudo vigilar el Wi-Fi", e);
            callbackWifi = null;
        }
    }

    private void dejarDeVigilarWifi() {
        if (administradorRed == null) {
            return;
        }
        if (callbackWifi != null) {
            try {
                administradorRed.unregisterNetworkCallback(callbackWifi);
            } catch (IllegalArgumentException e) {
            }
            callbackWifi = null;
        }
        administradorRed.bindProcessToNetwork(null);
        redWifi = null;
    }

    private void alPulsarGrabar() {
        if (grabador.estaGrabando()) {
            grabador.detener();
            actualizarInterfazGrabacion();
            return;
        }
        if (necesitaPermisoAlmacenamiento()) {
            accionPendiente = ACCION_GRABAR;
            lanzadorPermisoAlmacenamiento.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        iniciarGrabacion();
    }

    private void iniciarGrabacion() {
        if (!lectorVideo.estaReproduciendo()) {
            mostrarToast(R.string.msg_grabar_sin_video, true);
            return;
        }
        grabador.iniciar();
        actualizarInterfazGrabacion();
    }

    @Override
    public void onGrabacionTerminada(boolean exito, String mensaje) {
        if (isDestroyed()) {
            return;
        }
        actualizarInterfazGrabacion();
        Toast.makeText(this, mensaje, Toast.LENGTH_LONG).show();
    }

    private void actualizarInterfazGrabacion() {
        boolean grabando = grabador.estaGrabando();
        boolean guardando = grabador.estaGuardando();
        textoGrabando.setVisibility(grabando && !guardando ? View.VISIBLE : View.GONE);
        botonGrabar.setEnabled(!guardando);
        if (guardando) {
            botonGrabar.setText(R.string.boton_guardando);
        } else if (grabando) {
            botonGrabar.setText(R.string.boton_detener_grabacion);
        } else {
            botonGrabar.setText(R.string.boton_grabar);
        }
    }

    private boolean necesitaPermisoAlmacenamiento() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && !permisoConcedido(Manifest.permission.WRITE_EXTERNAL_STORAGE);
    }

    private void pedirFoto() {
        if (necesitaPermisoAlmacenamiento()) {
            accionPendiente = ACCION_FOTO;
            lanzadorPermisoAlmacenamiento.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        descargarFoto();
    }

    private void descargarFoto() {
        if (descargandoFoto) {
            return;
        }
        descargandoFoto = true;
        botonFoto.setEnabled(false);
        try {
            hiloRed.execute(() -> {
                String mensaje;
                try {
                    guardarFotoEnGaleria(descargarImagen());
                    mensaje = getString(R.string.msg_foto_guardada, CARPETA);
                } catch (Exception errorCaptura) {
                    Log.w(TAG, "Falló /capture", errorCaptura);
                    mensaje = guardarUltimoCuadroComoFoto();
                }
                final String mensajeFinal = mensaje;
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        descargandoFoto = false;
                        botonFoto.setEnabled(true);
                        Toast.makeText(this, mensajeFinal, Toast.LENGTH_SHORT).show();
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            descargandoFoto = false;
            botonFoto.setEnabled(true);
        }
    }

    // Respaldo: guarda el último cuadro del video
    private String guardarUltimoCuadroComoFoto() {
        byte[] cuadro = lectorVideo.getUltimoJpeg();
        if (cuadro == null) {
            return getString(R.string.msg_foto_error);
        }
        try {
            guardarFotoEnGaleria(cuadro);
            return getString(R.string.msg_foto_guardada_del_video, CARPETA);
        } catch (IOException e) {
            Log.e(TAG, "No se pudo guardar el cuadro del video", e);
            return getString(R.string.msg_foto_error);
        }
    }

    private byte[] descargarImagen() throws IOException {
        URL url = new URL(URL_FOTO);
        Network red = redWifi;
        HttpURLConnection conexionHttp =
                (HttpURLConnection) (red != null ? red.openConnection(url) : url.openConnection());
        conexionHttp.setConnectTimeout(TIEMPO_CONEXION_HTTP_MS);
        conexionHttp.setReadTimeout(TIEMPO_LECTURA_HTTP_MS);
        conexionHttp.setUseCaches(false);
        try {
            int codigo = conexionHttp.getResponseCode();
            if (codigo != HttpURLConnection.HTTP_OK) {
                throw new IOException("La cámara respondió HTTP " + codigo);
            }
            byte[] datos;
            try (InputStream entrada = conexionHttp.getInputStream()) {
                datos = leerTodo(entrada);
            }
            if (datos.length < 2 || (datos[0] & 0xFF) != 0xFF || (datos[1] & 0xFF) != 0xD8) {
                throw new IOException("La respuesta no es un JPEG");
            }
            return datos;
        } finally {
            conexionHttp.disconnect();
        }
    }

    private static byte[] leerTodo(InputStream entrada) throws IOException {
        java.io.ByteArrayOutputStream bufer = new java.io.ByteArrayOutputStream();
        byte[] trozo = new byte[8192];
        int leidos;
        while ((leidos = entrada.read(trozo)) != -1) {
            bufer.write(trozo, 0, leidos);
        }
        return bufer.toByteArray();
    }

    @SuppressWarnings("deprecation")
    private void guardarFotoEnGaleria(byte[] datos) throws IOException {
        ContentResolver resolver = getContentResolver();
        String nombreArchivo = "RC_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(new Date()) + ".jpg";

        ContentValues valores = new ContentValues();
        valores.put(MediaStore.Images.Media.DISPLAY_NAME, nombreArchivo);
        valores.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");

        Uri coleccion;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            valores.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + CARPETA);
            valores.put(MediaStore.Images.Media.IS_PENDING, 1);
            coleccion = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        } else {
            File carpeta = new File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), CARPETA);
            if (!carpeta.exists() && !carpeta.mkdirs()) {
                throw new IOException("No se pudo crear la carpeta " + carpeta);
            }
            valores.put(MediaStore.Images.Media.DATA, new File(carpeta, nombreArchivo).getAbsolutePath());
            coleccion = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        }

        Uri uri = resolver.insert(coleccion, valores);
        if (uri == null) {
            throw new IOException("MediaStore no creó la imagen");
        }
        try {
            try (OutputStream salida = resolver.openOutputStream(uri)) {
                if (salida == null) {
                    throw new IOException("No se pudo abrir la imagen para escribir");
                }
                salida.write(datos);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                valores.clear();
                valores.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, valores, null, null);
            }
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
    }

    private void actualizarInterfazEstado(ConexionBluetooth.Estado estado) {
        int textoId;
        int colorId;
        int textoBotonId;
        switch (estado) {
            case CONECTANDO:
                textoId = R.string.estado_conectando;
                colorId = R.color.estado_conectando;
                textoBotonId = R.string.boton_cancelar;
                break;
            case CONECTADO:
                textoId = R.string.estado_conectado;
                colorId = R.color.estado_conectado;
                textoBotonId = R.string.boton_desconectar;
                break;
            case DESCONECTADO:
            default:
                textoId = R.string.estado_desconectado;
                colorId = R.color.estado_desconectado;
                textoBotonId = R.string.boton_conectar;
                break;
        }
        textoEstado.setText(textoId);
        textoEstado.setTextColor(ContextCompat.getColor(this, colorId));
        botonConectar.setText(textoBotonId);
        habilitarControles(estado == ConexionBluetooth.Estado.CONECTADO);
    }

    private void habilitarControles(boolean habilitar) {
        View[] controles = {botonAdelante, botonAtras, botonIzquierda, botonDerecha, botonAlto};
        for (View control : controles) {
            control.setEnabled(habilitar);
            control.setAlpha(habilitar ? 1f : 0.4f);
        }
        grupoVelocidad.setEnabled(habilitar);
    }

    private void mostrarToast(int idTexto, boolean largo) {
        Toast.makeText(this, idTexto, largo ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }
}
