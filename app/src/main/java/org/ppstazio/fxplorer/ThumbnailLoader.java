package org.ppstazio.fxplorer;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Produce e conserva le anteprime di foto, video e PDF.
 *
 * Tre accorgimenti servono a non rallentare lo scorrimento della lista:
 * le anteprime gia' calcolate restano in una cache in memoria; una stessa anteprima non viene
 * accodata due volte, e chi la sta aspettando viene avvisato insieme; i file che non producono
 * un'anteprima (corrotti, formati che il decoder non gestisce) vengono ricordati come tali,
 * cosi' non si ritentano a ogni riga che scorre.
 */
final class ThumbnailLoader {

    interface Callback {
        /** {@code thumbnail} e' null se l'anteprima non si e' potuta produrre. */
        void onThumbnailReady(String key, Bitmap thumbnail);
    }

    private final LruCache<String, Bitmap> cache;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Chi sta aspettando ciascuna anteprima in lavorazione. */
    private final Map<String, List<Callback>> waiting = new HashMap<>();

    /** Chiavi che non hanno prodotto un'anteprima: non si ritentano. */
    private final Set<String> failed = new HashSet<>();

    private final Size size;

    ThumbnailLoader(int sizePx) {
        size = new Size(sizePx, sizePx);
        // Un ottavo della memoria concessa all'app: a ~44 KB per anteprima sono centinaia di righe.
        int limitBytes = (int) Math.min(Runtime.getRuntime().maxMemory() / 8, Integer.MAX_VALUE);
        cache = new LruCache<String, Bitmap>(limitBytes) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount();
            }
        };
    }

    /**
     * Chiave della cache. Include data di modifica e dimensione, cosi' se il file cambia
     * l'anteprima viene rifatta invece di restare quella vecchia.
     */
    static String keyOf(FsEntry entry) {
        return entry.file.getAbsolutePath() + '|' + entry.lastModified + '|' + entry.size;
    }

    Bitmap cached(String key) {
        return cache.get(key);
    }

    synchronized boolean hasFailed(String key) {
        return failed.contains(key);
    }

    /** Chiede l'anteprima; il callback arriva sul main thread, anche in caso di fallimento. */
    void request(final FsEntry entry, final String key, final Callback callback) {
        synchronized (this) {
            List<Callback> queue = waiting.get(key);
            if (queue != null) {
                queue.add(callback);
                return;
            }
            queue = new ArrayList<>(1);
            queue.add(callback);
            waiting.put(key, queue);
        }
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap thumbnail = decode(entry);
                final List<Callback> queue;
                synchronized (ThumbnailLoader.this) {
                    if (thumbnail != null) {
                        cache.put(key, thumbnail);
                    } else {
                        failed.add(key);
                    }
                    queue = waiting.remove(key);
                }
                if (queue == null) {
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        for (Callback callback : queue) {
                            callback.onThumbnailReady(key, thumbnail);
                        }
                    }
                });
            }
        });
    }

    void shutdown() {
        pool.shutdownNow();
    }

    private Bitmap decode(FsEntry entry) {
        try {
            switch (entry.preview) {
                case IMAGE:
                    // Gestisce anche la rotazione EXIF e i formati moderni come HEIF.
                    return ThumbnailUtils.createImageThumbnail(entry.file, size, null);
                case VIDEO:
                    return ThumbnailUtils.createVideoThumbnail(entry.file, size, null);
                case PDF:
                    return renderPdfFirstPage(entry.file);
                default:
                    return null;
            }
        } catch (Exception e) {
            // File corrotto, formato che il decoder non gestisce, PDF protetto o lettura negata.
            Log.w(MainActivity.TAG, "anteprima non disponibile per " + entry.getName() + ": " + e);
            return null;
        }
    }

    /**
     * Prima pagina di un PDF, ridotta senza deformarla perche' stia nel riquadro, su fondo bianco.
     * Ogni chiamata apre un proprio renderer: non sono condivisibili fra thread, e il pool ne usa due.
     */
    private Bitmap renderPdfFirstPage(File file) throws IOException {
        PdfRenderer renderer = PdfPages.openRenderer(file);
        try {
            if (renderer.getPageCount() == 0) {
                return null;
            }
            PdfRenderer.Page page = renderer.openPage(0);
            try {
                float scale = Math.min((float) size.getWidth() / page.getWidth(),
                        (float) size.getHeight() / page.getHeight());
                int width = Math.max(1, Math.round(page.getWidth() * scale));
                int height = Math.max(1, Math.round(page.getHeight() * scale));
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                // Le pagine PDF sono trasparenti dove non c'e' contenuto: sotto va la carta.
                bitmap.eraseColor(Color.WHITE);
                Matrix fit = new Matrix();
                fit.setScale((float) width / page.getWidth(), (float) height / page.getHeight());
                page.render(bitmap, null, fit, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return bitmap;
            } finally {
                page.close();
            }
        } finally {
            renderer.close();
        }
    }
}
