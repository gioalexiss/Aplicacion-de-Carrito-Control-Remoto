package com.example.rc_car;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Graba el video en MP4 (H.264) en Movies/RC_Car. */
public class GrabadorVideo {

    public interface Listener {
        void onGrabacionTerminada(boolean exito, String mensaje);
    }

    private static final String TAG = "GrabadorVideo";
    private static final String TIPO_VIDEO = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int CUADROS_POR_SEGUNDO_NOMINAL = 15;
    private static final int SEGUNDOS_ENTRE_CUADROS_CLAVE = 1;
    private static final long ESPERA_SALIDA_US = 10_000;
    private static final long TIEMPO_MAXIMO_CIERRE_MS = 3000;

    private final Context contexto;
    private final String carpeta;
    private final Handler handlerPrincipal = new Handler(Looper.getMainLooper());
    private volatile Listener listener;

    private boolean grabando = false;
    private boolean finSolicitado = false;
    private MediaCodec codificador;
    private Surface superficieEntrada;
    private Rect areaDestino;
    private long cuadrosDibujados = 0;

    private MediaMuxer muxer;
    private Uri uriVideo;                      
    private ParcelFileDescriptor descriptorVideo;
    private File archivoVideo;                 
    private String nombreArchivo;

    public GrabadorVideo(Context contexto, String carpeta, Listener listener) {
        this.contexto = contexto.getApplicationContext();
        this.carpeta = carpeta;
        this.listener = listener;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public synchronized boolean estaGrabando() {
        return grabando;
    }

    public synchronized boolean estaGuardando() {
        return grabando && finSolicitado;
    }

    public synchronized void iniciar() {
        if (grabando) {
            return;
        }
        grabando = true;
        finSolicitado = false;
        cuadrosDibujados = 0;
    }

    public synchronized void detener() {
        if (!grabando || finSolicitado) {
            return;
        }
        if (codificador == null) {
            grabando = false;
            avisar(false, "No llegó ningún cuadro del video; no se grabó nada.");
            return;
        }
        finSolicitado = true;
    }

    public synchronized void agregarFotograma(Bitmap cuadro) {
        if (!grabando || finSolicitado) {
            return;
        }
        try {
            if (codificador == null) {
                prepararCodificador(cuadro.getWidth(), cuadro.getHeight());
            }
            Canvas lienzo = superficieEntrada.lockHardwareCanvas();
            try {
                lienzo.drawColor(Color.BLACK);
                lienzo.drawBitmap(cuadro, null, areaDestino, null);
            } finally {
                superficieEntrada.unlockCanvasAndPost(lienzo);
            }
            cuadrosDibujados++;
        } catch (Exception e) {
            Log.e(TAG, "Error al grabar un cuadro", e);
            if (codificador == null) {
                liberarTodo(false);
                grabando = false;
                avisar(false, "Este celular no pudo iniciar la grabación: " + e.getMessage());
            } else {
                finSolicitado = true;
            }
        }
    }

    private void prepararCodificador(int anchoCuadro, int altoCuadro) throws IOException {
        int ancho = anchoCuadro & ~1;
        int alto = altoCuadro & ~1;

        MediaFormat formato = MediaFormat.createVideoFormat(TIPO_VIDEO, ancho, alto);
        formato.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        formato.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(1_000_000, ancho * alto * 4));
        formato.setInteger(MediaFormat.KEY_FRAME_RATE, CUADROS_POR_SEGUNDO_NOMINAL);
        formato.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, SEGUNDOS_ENTRE_CUADROS_CLAVE);

        codificador = MediaCodec.createEncoderByType(TIPO_VIDEO);
        codificador.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        superficieEntrada = codificador.createInputSurface();
        codificador.start();
        areaDestino = new Rect(0, 0, ancho, alto);

        muxer = crearMuxer();

        final MediaCodec codificadorDeEstaGrabacion = codificador;
        final MediaMuxer muxerDeEstaGrabacion = muxer;
        new Thread(() -> drenar(codificadorDeEstaGrabacion, muxerDeEstaGrabacion),
                "Grabador-Drenado").start();
        Log.d(TAG, "Grabando " + ancho + "x" + alto + " en " + nombreArchivo);
    }

    private MediaMuxer crearMuxer() throws IOException {
        nombreArchivo = "RC_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + ".mp4";

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues valores = new ContentValues();
            valores.put(MediaStore.Video.Media.DISPLAY_NAME, nombreArchivo);
            valores.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            valores.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/" + carpeta);
            valores.put(MediaStore.Video.Media.IS_PENDING, 1);
            ContentResolver resolver = contexto.getContentResolver();
            uriVideo = resolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), valores);
            if (uriVideo == null) {
                throw new IOException("MediaStore no creó el video");
            }
            descriptorVideo = resolver.openFileDescriptor(uriVideo, "rw");
            if (descriptorVideo == null) {
                throw new IOException("No se pudo abrir el video para escribir");
            }
            return new MediaMuxer(descriptorVideo.getFileDescriptor(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }

        File directorio = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), carpeta);
        if (!directorio.exists() && !directorio.mkdirs()) {
            throw new IOException("No se pudo crear la carpeta " + directorio);
        }
        archivoVideo = new File(directorio, nombreArchivo);
        return new MediaMuxer(archivoVideo.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    private void drenar(MediaCodec cod, MediaMuxer mux) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int pista = -1;
        boolean muxerIniciado = false;
        boolean finEnviado = false;
        long limiteCierre = 0;
        long muestrasEscritas = 0;
        String error = null;

        try {
            while (true) {
                if (!finEnviado && finFueSolicitado()) {
                    pausarDibujoYEnviarFin(cod);
                    finEnviado = true;
                    limiteCierre = SystemClock.elapsedRealtime() + TIEMPO_MAXIMO_CIERRE_MS;
                }
                if (finEnviado && SystemClock.elapsedRealtime() > limiteCierre) {
                    Log.w(TAG, "El codificador no entregó el fin de video a tiempo");
                    break;
                }

                int indice = cod.dequeueOutputBuffer(info, ESPERA_SALIDA_US);
                if (indice == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    continue;
                }
                if (indice == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    pista = mux.addTrack(cod.getOutputFormat());
                    mux.start();
                    muxerIniciado = true;
                    continue;
                }
                if (indice < 0) {
                    continue;
                }

                ByteBuffer datos = cod.getOutputBuffer(indice);
                boolean esConfiguracion = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (datos != null && info.size > 0 && !esConfiguracion && muxerIniciado) {
                    datos.position(info.offset);
                    datos.limit(info.offset + info.size);
                    mux.writeSampleData(pista, datos, info);
                    muestrasEscritas++;
                }
                cod.releaseOutputBuffer(indice, false);

                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error durante la grabación", e);
            error = e.getMessage();
        }

        boolean exito = false;
        if (muxerIniciado && muestrasEscritas > 0) {
            try {
                mux.stop();
                exito = true;
            } catch (RuntimeException e) {
                Log.e(TAG, "No se pudo cerrar el MP4", e);
                error = e.getMessage();
            }
        }

        synchronized (this) {
            liberarTodo(exito);
            grabando = false;
            finSolicitado = false;
        }

        if (exito) {
            avisar(true, "Video guardado en Movies/" + carpeta + " (" + nombreArchivo + ")");
        } else {
            avisar(false, "No se pudo guardar el video"
                    + (error != null ? ": " + error : "."));
        }
    }

    private synchronized boolean finFueSolicitado() {
        return finSolicitado;
    }

    private synchronized void pausarDibujoYEnviarFin(MediaCodec cod) {
        cod.signalEndOfInputStream();
    }

    private void liberarTodo(boolean archivoValido) {
        if (codificador != null) {
            try {
                codificador.stop();
            } catch (RuntimeException ignorada) {
            }
            codificador.release();
            codificador = null;
        }
        if (superficieEntrada != null) {
            superficieEntrada.release();
            superficieEntrada = null;
        }
        if (muxer != null) {
            try {
                muxer.release();
            } catch (RuntimeException ignorada) {
            }
            muxer = null;
        }
        if (descriptorVideo != null) {
            try {
                descriptorVideo.close();
            } catch (IOException ignorada) {
            }
            descriptorVideo = null;
        }
        publicarODescartar(archivoValido);
    }

    private void publicarODescartar(boolean archivoValido) {
        ContentResolver resolver = contexto.getContentResolver();
        if (uriVideo != null) {
            if (archivoValido) {
                ContentValues valores = new ContentValues();
                valores.put(MediaStore.Video.Media.IS_PENDING, 0);
                resolver.update(uriVideo, valores, null, null);
            } else {
                resolver.delete(uriVideo, null, null);
            }
            uriVideo = null;
        }
        if (archivoVideo != null) {
            if (archivoValido) {
                MediaScannerConnection.scanFile(contexto,
                        new String[]{archivoVideo.getAbsolutePath()},
                        new String[]{"video/mp4"}, null);
            } else if (archivoVideo.exists() && !archivoVideo.delete()) {
                Log.w(TAG, "No se pudo borrar " + archivoVideo);
            }
            archivoVideo = null;
        }
    }

    private void avisar(final boolean exito, final String mensaje) {
        handlerPrincipal.post(() -> {
            Listener l = listener;
            if (l != null) {
                l.onGrabacionTerminada(exito, mensaje);
            }
        });
    }
}
