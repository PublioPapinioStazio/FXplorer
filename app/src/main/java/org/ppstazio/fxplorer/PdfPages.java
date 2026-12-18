package org.ppstazio.fxplorer;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.util.Size;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Il documento PDF aperto nel visore, con tutto il lavoro che tocca il disco o il motore di
 * rendering di Android.
 *
 * {@link PdfRenderer} non e' thread-safe e tiene aperta una sola pagina alla volta: per questo ogni
 * operazione passa da un unico thread di servizio, e i risultati arrivano sul main thread.
 *
 * Le richieste diventate inutili prima di essere eseguite (pagine uscite dallo schermo, zoom
 * cambiato) vengono saltate: cosi' uno scorrimento veloce su un documento lungo non lascia dietro
 * di se' una coda di pagine da disegnare che nessuno guardera' piu'.
 */
final class PdfPages {

    /** Perche' il documento non si e' potuto aprire. */
    enum Failure {

        /** File illeggibile, danneggiato o non PDF. */
        UNREADABLE,
        /** Protetto da password: il motore di Android non lo apre. */
        PASSWORD,
        /** Il documento non ha pagine. */
        EMPTY
    }

    interface OpenCallback {

        /** Dimensioni delle pagine in punti (1/72 di pollice), nell'ordine del documento. */
        void onOpened(Size[] pageSizes);

        void onFailed(Failure failure);
    }

    interface PageCallback {

        /**
         * Pagina intera pronta. {@code bitmap} e' null se la richiesta e' stata saltata perche' la
         * pagina non serviva piu' ({@code failed} false) oppure se il disegno e' fallito
         * ({@code failed} true): nel primo caso la si puo' richiedere, nel secondo non serve.
         */
        void onPageRendered(Bitmap bitmap, boolean failed);
    }

    interface RegionCallback {

        /** Porzione pronta. Non arriva se la richiesta e' stata saltata o se il disegno e' fallito. */
        void onRegionRendered(Bitmap bitmap);
    }

    private static final String PDF_TAG = MainActivity.TAG;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Usato solo dal thread di servizio. */
    private PdfRenderer renderer;

    /** Intervallo delle pagine che servono ancora: lo aggiorna la vista a ogni spostamento. */
    private volatile int wantedFirst = 0;
    private volatile int wantedLast = Integer.MAX_VALUE;

    /** Le porzioni chieste per uno zoom o una posizione ormai superati non si disegnano. */
    private volatile int wantedRegionGeneration;

    /** Alzato da {@link #close()}: da quel momento non si lavora e non si consegna piu' nulla. */
    private volatile boolean closed;

    /**
     * Apre un PDF in sola lettura. Il renderer prende in carico il descrittore e lo chiude con
     * se stesso; se pero' la creazione fallisce va chiuso qui, o resterebbe aperto.
     */
    static PdfRenderer openRenderer(File file) throws IOException {
        ParcelFileDescriptor descriptor =
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            return new PdfRenderer(descriptor);
        } catch (IOException | RuntimeException e) {
            descriptor.close();
            throw e;
        }
    }

    /** Apre il documento e ne legge le dimensioni delle pagine, che servono a impaginarlo. */
    void open(final File file, final OpenCallback callback) {
        if (closed) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (closed) {
                    return;
                }
                Size[] sizes = null;
                Failure failure = null;
                try {
                    renderer = openRenderer(file);
                    int count = renderer.getPageCount();
                    if (count == 0) {
                        failure = Failure.EMPTY;
                    } else {
                        sizes = new Size[count];
                        for (int i = 0; i < count; i++) {
                            PdfRenderer.Page page = renderer.openPage(i);
                            try {
                                sizes[i] = new Size(Math.max(1, page.getWidth()),
                                        Math.max(1, page.getHeight()));
                            } finally {
                                page.close();
                            }
                        }
                    }
                } catch (SecurityException e) {
                    // E' cosi' che PdfRenderer segnala un documento protetto da password.
                    failure = Failure.PASSWORD;
                    Log.w(PDF_TAG, "PDF protetto: " + file.getAbsolutePath(), e);
                } catch (IOException | RuntimeException e) {
                    failure = Failure.UNREADABLE;
                    Log.w(PDF_TAG, "PDF non apribile: " + file.getAbsolutePath(), e);
                }
                if (failure != null) {
                    closeRenderer();
                }
                final Size[] result = sizes;
                final Failure reason = failure;
                deliver(new Runnable() {
                    @Override
                    public void run() {
                        if (reason == null) {
                            callback.onOpened(result);
                        } else {
                            callback.onFailed(reason);
                        }
                    }
                });
            }
        });
    }

    /**
     * Dice quali pagine servono ancora. Le richieste fuori da questo intervallo, se non sono
     * ancora partite, vengono saltate.
     */
    void setWantedPages(int first, int last) {
        wantedFirst = first;
        wantedLast = last;
    }

    /** Le porzioni di una generazione diversa da questa, se non sono ancora partite, si saltano. */
    void setRegionGeneration(int generation) {
        wantedRegionGeneration = generation;
    }

    /** Disegna una pagina intera in un bitmap di queste dimensioni, su fondo bianco. */
    void renderPage(final int index, final int width, final int height,
                    final PageCallback callback) {
        if (closed) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (closed || renderer == null) {
                    return;
                }
                if (!isWanted(index)) {
                    deliverPage(callback, null, false);
                    return;
                }
                Bitmap bitmap = null;
                try {
                    bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    PdfRenderer.Page page = renderer.openPage(index);
                    try {
                        Matrix fit = new Matrix();
                        fit.setScale((float) width / page.getWidth(),
                                (float) height / page.getHeight());
                        draw(page, bitmap, fit);
                    } finally {
                        page.close();
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    bitmap = null;
                    Log.w(PDF_TAG, "pagina " + (index + 1) + " non disegnata: " + e);
                }
                deliverPage(callback, bitmap, bitmap == null);
            }
        });
    }

    /**
     * Disegna solo una porzione di pagina, a risoluzione piena: serve allo zoom, dove disegnare
     * l'intera pagina ingrandita richiederebbe troppa memoria.
     *
     * @param transform porta i punti della pagina nei pixel del bitmap: scala e spostamento.
     */
    void renderRegion(final int index, final int generation, final Matrix transform,
                      final int width, final int height, final RegionCallback callback) {
        if (closed) {
            return;
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                if (closed || renderer == null) {
                    return;
                }
                if (generation != wantedRegionGeneration || !isWanted(index)) {
                    return;
                }
                final Bitmap bitmap;
                try {
                    bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                    PdfRenderer.Page page = renderer.openPage(index);
                    try {
                        draw(page, bitmap, transform);
                    } finally {
                        page.close();
                    }
                } catch (RuntimeException | OutOfMemoryError e) {
                    Log.w(PDF_TAG, "porzione di pagina " + (index + 1) + " non disegnata: " + e);
                    return;
                }
                deliver(new Runnable() {
                    @Override
                    public void run() {
                        callback.onRegionRendered(bitmap);
                    }
                });
            }
        });
    }

    /**
     * Chiude il documento. Il lavoro gia' in coda viene saltato e nessun risultato viene piu'
     * consegnato, quindi la schermata puo' sparire senza aspettare.
     */
    void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.execute(new Runnable() {
            @Override
            public void run() {
                closeRenderer();
            }
        });
        worker.shutdown();
    }

    private boolean isWanted(int index) {
        return index >= wantedFirst && index <= wantedLast;
    }

    /** Le pagine PDF sono trasparenti dove non c'e' contenuto: sotto ci va il bianco della carta. */
    private static void draw(PdfRenderer.Page page, Bitmap bitmap, Matrix transform) {
        bitmap.eraseColor(Color.WHITE);
        page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
    }

    private void closeRenderer() {
        if (renderer != null) {
            renderer.close();
            renderer = null;
        }
    }

    private void deliverPage(final PageCallback callback, final Bitmap bitmap,
                             final boolean failed) {
        deliver(new Runnable() {
            @Override
            public void run() {
                callback.onPageRendered(bitmap, failed);
            }
        });
    }

    /** Porta un risultato sul main thread, a meno che nel frattempo il documento sia stato chiuso. */
    private void deliver(final Runnable result) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!closed) {
                    result.run();
                }
            }
        });
    }
}
