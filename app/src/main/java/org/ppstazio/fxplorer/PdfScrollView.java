package org.ppstazio.fxplorer;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.LruCache;
import android.util.Size;
import android.util.SparseArray;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import java.util.HashSet;
import java.util.Set;

/**
 * Mostra le pagine di un PDF una sotto l'altra, da scorrere in continuo e da ingrandire con due
 * dita o con il doppio tocco.
 *
 * **Impaginazione.** Tutto e' calcolato a zoom 1, in pixel della vista: la pagina piu' larga
 * occupa l'intera larghezza, le altre sono in proporzione e centrate, con uno spazio fisso fra
 * l'una e l'altra. Lo zoom moltiplica queste misure; lo spostamento e' espresso in pixel del
 * contenuto gia' ingrandito.
 *
 * **Nitidezza con memoria limitata.** Ogni pagina ha un bitmap di base, grande quanto serve a
 * zoom 1, tenuto in una cache LRU. Ingrandendo, la base si allarga e perde definizione: per questo,
 * appena il gesto si ferma, si fa ridisegnare a risoluzione piena **solo la parte visibile** di
 * ciascuna pagina. Cosi' la memoria resta intorno a uno schermo qualunque sia lo zoom, mentre
 * l'intera pagina a 4x occuperebbe decine di MB.
 */
public class PdfScrollView extends View {

    /** Avvisa quando cambia la pagina che occupa il centro dello schermo. */
    interface PageListener {

        /** @param page indice della pagina, a partire da 0. */
        void onPageChanged(int page, int count);
    }

    private static final float MIN_ZOOM = 1f;
    private static final float MAX_ZOOM = 4f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;
    private static final long ZOOM_ANIMATION_MS = 250;

    /** Attesa dopo l'ultimo movimento prima di chiedere le porzioni nitide. */
    private static final long SETTLE_DELAY_MS = 150;

    /** Lato massimo di un bitmap: oltre, alcune GPU non riescono a disegnarlo. */
    private static final int MAX_BITMAP_SIDE = 4096;

    /** Pixel massimi della base di una pagina: protegge dalle pagine lunghissime, come gli scontrini. */
    private static final float MAX_PAGE_PIXELS = 4_000_000f;

    /** Spazio fra le pagine, in dp. */
    private static final float GAP_DP = 8f;

    private final float gap;
    private final int backgroundColor;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint blankPaint = new Paint();
    private final RectF pageRect = new RectF();

    private final OverScroller scroller;
    private final GestureDetector gestures;
    private final ScaleGestureDetector scaleGestures;

    /** Basi delle pagine, per indice. Il limite e' in byte. */
    private final LruCache<Integer, Bitmap> baseCache;
    private final Set<Integer> pendingBases = new HashSet<>();
    private final Set<Integer> failedBases = new HashSet<>();

    /** Porzione nitida per ciascuna pagina visibile, valida solo allo zoom per cui e' stata fatta. */
    private final SparseArray<Region> regions = new SparseArray<>();

    private PdfPages pages;
    private Size[] pageSizes;
    private PageListener listener;

    // Impaginazione a zoom 1, in pixel della vista.
    private float[] pageLeft;
    private float[] pageTop;
    private float[] pageWidth;
    private float[] pageHeight;
    /** Frazione della misura di impaginazione con cui e' disegnata la base: 1 salvo pagine enormi. */
    private float[] baseScale;
    private float documentHeight;
    /** Larghezza per cui e' calcolata l'impaginazione; 0 finche' non c'e'. */
    private int layoutWidth;

    private float zoom = MIN_ZOOM;
    private float offsetX;
    private float offsetY;

    /** Cambia quando le basi in arrivo non corrispondono piu' all'impaginazione. */
    private int layoutGeneration;
    /** Cambia a ogni nuova serie di porzioni nitide: quelle delle serie precedenti si scartano. */
    private int regionGeneration;

    private int firstVisible = -1;
    private int lastVisible = -1;
    private int currentPage = -1;

    /** Posizione da applicare appena c'e' l'impaginazione (vedi {@link #getPosition()}). */
    private float pendingPosition;

    /** true se nel gesto in corso c'e' stato uno zoom a due dita: il lancio finale si ignora. */
    private boolean scaledInGesture;

    private ValueAnimator zoomAnimator;

    private final Runnable settle = new Runnable() {
        @Override
        public void run() {
            requestRegions();
        }
    };

    private static final class Region {

        final float zoom;
        /** Dove sta la porzione, in pixel del contenuto ingrandito. */
        final Rect rect;
        final Bitmap bitmap;

        Region(float zoom, Rect rect, Bitmap bitmap) {
            this.zoom = zoom;
            this.rect = rect;
            this.bitmap = bitmap;
        }
    }

    public PdfScrollView(Context context) {
        this(context, null);
    }

    public PdfScrollView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PdfScrollView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        gap = GAP_DP * getResources().getDisplayMetrics().density;
        backgroundColor = ContextCompat.getColor(context, R.color.pdf_viewer_background);
        blankPaint.setColor(Color.WHITE);
        scroller = new OverScroller(context);

        // Un quarto della memoria concessa all'app: bastano parecchie pagine a tutto schermo.
        int limitBytes = (int) Math.min(Runtime.getRuntime().maxMemory() / 4, Integer.MAX_VALUE);
        baseCache = new LruCache<Integer, Bitmap>(limitBytes) {
            @Override
            protected int sizeOf(Integer key, Bitmap value) {
                return value.getByteCount();
            }
        };

        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                // Un dito sullo schermo ferma il lancio e lo zoom animato in corso.
                scroller.forceFinished(true);
                if (zoomAnimator != null) {
                    zoomAnimator.cancel();
                }
                scaledInGesture = false;
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent first, @NonNull MotionEvent current,
                                    float distanceX, float distanceY) {
                if (scaleGestures.isInProgress()) {
                    return false;
                }
                scrollContentBy(distanceX, distanceY);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent first, @NonNull MotionEvent current,
                                   float velocityX, float velocityY) {
                if (scaleGestures.isInProgress() || scaledInGesture) {
                    return false;
                }
                fling(velocityX, velocityY);
                return true;
            }

            @Override
            public boolean onDoubleTapEvent(@NonNull MotionEvent e) {
                // Si parte al sollevamento del secondo tocco, non in onDoubleTap: subito dopo
                // onDoubleTap arriva onDown, che fermerebbe l'animazione appena avviata.
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    // Da ingrandito si torna a pagina intera, altrimenti si ingrandisce sul punto.
                    float target = zoom > MIN_ZOOM + 0.01f ? MIN_ZOOM : DOUBLE_TAP_ZOOM;
                    animateZoom(target, e.getX(), e.getY());
                }
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                return performClick();
            }
        });
        gestures.setIsLongpressEnabled(false);

        scaleGestures = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
                        scaledInGesture = true;
                        return true;
                    }

                    @Override
                    public boolean onScale(@NonNull ScaleGestureDetector detector) {
                        zoomTo(zoom * detector.getScaleFactor(),
                                detector.getFocusX(), detector.getFocusY());
                        return true;
                    }

                    @Override
                    public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
                        scheduleSettle();
                    }
                });
        // Il doppio tocco serve gia' allo zoom a scatti: niente zoom con doppio tocco e trascinamento.
        scaleGestures.setQuickScaleEnabled(false);
    }

    void setPageListener(PageListener listener) {
        this.listener = listener;
    }

    /**
     * Mostra il documento.
     *
     * @param position dove riprendere la lettura, come restituito da {@link #getPosition()}.
     */
    void setDocument(PdfPages pages, Size[] pageSizes, float position) {
        this.pages = pages;
        this.pageSizes = pageSizes;
        pendingPosition = position;
        layoutPages();
        refresh();
    }

    /**
     * Punto di lettura: indice della pagina in cima allo schermo, piu' la frazione di quella
     * pagina gia' superata. Non dipende da zoom ne' da larghezza, quindi sopravvive alla rotazione.
     */
    float getPosition() {
        if (!hasLayout()) {
            return pendingPosition;
        }
        float top = Math.max(0f, offsetY / zoom);
        int page = pageAt(top);
        float start = pageTop[page] - gap;
        float fraction = (top - start) / (pageHeight[page] + gap);
        return page + Math.max(0f, Math.min(fraction, 0.999f));
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        layoutPages();
        refresh();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(settle);
        if (zoomAnimator != null) {
            zoomAnimator.cancel();
        }
        scroller.forceFinished(true);
        super.onDetachedFromWindow();
    }

    /**
     * Il tocco singolo arriva a {@link #performClick()} dal rilevatore di gesti, solo quando e'
     * certo che non sia l'inizio di un doppio tocco: per questo non lo si chiama qui direttamente.
     */
    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!hasLayout()) {
            return super.onTouchEvent(event);
        }
        scaleGestures.onTouchEvent(event);
        gestures.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            scheduleSettle();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            offsetX = scroller.getCurrX();
            offsetY = scroller.getCurrY();
            clampOffsets();
            refresh();
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        canvas.drawColor(backgroundColor);
        if (!hasLayout() || firstVisible < 0) {
            return;
        }
        // Spostamento arrotondato: le porzioni nitide stanno su pixel interi, e la base deve
        // combaciare con loro.
        float left = Math.round(offsetX);
        float top = Math.round(offsetY);
        for (int i = firstVisible; i <= lastVisible; i++) {
            pageRect.set(pageLeft[i] * zoom - left, pageTop[i] * zoom - top,
                    (pageLeft[i] + pageWidth[i]) * zoom - left,
                    (pageTop[i] + pageHeight[i]) * zoom - top);
            Bitmap base = baseCache.get(i);
            if (base != null) {
                canvas.drawBitmap(base, null, pageRect, bitmapPaint);
            } else {
                canvas.drawRect(pageRect, blankPaint);
            }
            Region region = regions.get(i);
            if (region != null && region.zoom == zoom) {
                canvas.drawBitmap(region.bitmap, region.rect.left - left, region.rect.top - top,
                        null);
            }
        }
    }

    /** true quando c'e' un documento impaginato per la larghezza attuale. */
    private boolean hasLayout() {
        return pageSizes != null && layoutWidth > 0;
    }

    /**
     * Calcola l'impaginazione per la larghezza attuale, mantenendo il punto di lettura. Lo zoom
     * torna a 1: alla nuova larghezza il vecchio ingrandimento non avrebbe lo stesso significato.
     */
    private void layoutPages() {
        int width = getWidth();
        if (pageSizes == null || width <= 0 || getHeight() <= 0) {
            return;
        }
        float position = getPosition();
        if (width != layoutWidth) {
            // Le basi erano disegnate per l'altra larghezza.
            baseCache.evictAll();
            pendingBases.clear();
            failedBases.clear();
            layoutGeneration++;
        }
        clearRegions();

        int count = pageSizes.length;
        if (pageTop == null || pageTop.length != count) {
            pageLeft = new float[count];
            pageTop = new float[count];
            pageWidth = new float[count];
            pageHeight = new float[count];
            baseScale = new float[count];
        }
        float widest = 1f;
        for (Size size : pageSizes) {
            widest = Math.max(widest, size.getWidth());
        }
        float top = gap;
        for (int i = 0; i < count; i++) {
            float w = width * pageSizes[i].getWidth() / widest;
            float h = w * pageSizes[i].getHeight() / pageSizes[i].getWidth();
            pageLeft[i] = (width - w) / 2f;
            pageTop[i] = top;
            pageWidth[i] = w;
            pageHeight[i] = h;
            baseScale[i] = Math.min(1f, Math.min(
                    Math.min(MAX_BITMAP_SIDE / w, MAX_BITMAP_SIDE / h),
                    (float) Math.sqrt(MAX_PAGE_PIXELS / (w * h))));
            top += h + gap;
        }
        documentHeight = top;
        layoutWidth = width;
        currentPage = -1;

        zoom = MIN_ZOOM;
        offsetX = 0f;
        int page = Math.max(0, Math.min((int) position, count - 1));
        float fraction = Math.max(0f, Math.min(position - page, 1f));
        offsetY = pageTop[page] - gap + fraction * (pageHeight[page] + gap);
        clampOffsets();
    }

    /**
     * Indice della pagina a cui appartiene questa coordinata verticale a zoom 1. Ogni pagina si
     * prende anche lo spazio che la precede.
     */
    private int pageAt(float y) {
        int low = 0;
        int high = pageTop.length - 1;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (pageTop[middle] - gap <= y) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low;
    }

    /** Tiene il contenuto dentro lo schermo; un documento piu' corto dello schermo sta al centro. */
    private void clampOffsets() {
        float contentWidth = layoutWidth * zoom;
        float contentHeight = documentHeight * zoom;
        offsetX = Math.max(0f, Math.min(offsetX, Math.max(0f, contentWidth - getWidth())));
        if (contentHeight <= getHeight()) {
            offsetY = -(getHeight() - contentHeight) / 2f;
        } else {
            offsetY = Math.max(0f, Math.min(offsetY, contentHeight - getHeight()));
        }
    }

    private void scrollContentBy(float dx, float dy) {
        offsetX += dx;
        offsetY += dy;
        clampOffsets();
        refresh();
    }

    private void fling(float velocityX, float velocityY) {
        scroller.forceFinished(true);
        int maxX = (int) Math.max(0f, layoutWidth * zoom - getWidth());
        int minY;
        int maxY;
        float contentHeight = documentHeight * zoom;
        if (contentHeight <= getHeight()) {
            minY = Math.round(offsetY);
            maxY = minY;
        } else {
            minY = 0;
            maxY = (int) (contentHeight - getHeight());
        }
        scroller.fling(Math.round(offsetX), Math.round(offsetY), (int) -velocityX,
                (int) -velocityY, 0, maxX, minY, maxY);
        postInvalidateOnAnimation();
    }

    /** Porta lo zoom al valore dato tenendo fermo sotto il dito il punto (focusX, focusY). */
    private void zoomTo(float target, float focusX, float focusY) {
        float newZoom = Math.max(MIN_ZOOM, Math.min(target, MAX_ZOOM));
        if (newZoom == zoom || !hasLayout()) {
            return;
        }
        float documentX = (offsetX + focusX) / zoom;
        float documentY = (offsetY + focusY) / zoom;
        zoom = newZoom;
        offsetX = documentX * zoom - focusX;
        offsetY = documentY * zoom - focusY;
        clampOffsets();
        clearRegions();
        refresh();
    }

    private void animateZoom(float target, final float focusX, final float focusY) {
        if (zoomAnimator != null) {
            zoomAnimator.cancel();
        }
        scroller.forceFinished(true);
        zoomAnimator = ValueAnimator.ofFloat(zoom, target);
        zoomAnimator.setDuration(ZOOM_ANIMATION_MS);
        zoomAnimator.setInterpolator(new DecelerateInterpolator());
        zoomAnimator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(@NonNull ValueAnimator animation) {
                zoomTo((float) animation.getAnimatedValue(), focusX, focusY);
            }
        });
        zoomAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                scheduleSettle();
            }
        });
        zoomAnimator.start();
    }

    /**
     * Da chiamare dopo ogni cambio di posizione, zoom o impaginazione: ricalcola le pagine
     * visibili, chiede le basi che mancano, aggiorna l'indicatore di pagina e ridisegna.
     */
    private void refresh() {
        if (!hasLayout()) {
            return;
        }
        int count = pageSizes.length;
        float top = Math.max(0f, offsetY / zoom);
        float bottom = (offsetY + getHeight()) / zoom;
        firstVisible = pageAt(top);
        lastVisible = pageAt(bottom);

        // Una pagina in piu' sopra e sotto, cosi' scorrendo la si trova gia' pronta.
        int from = Math.max(0, firstVisible - 1);
        int to = Math.min(count - 1, lastVisible + 1);
        pages.setWantedPages(from, to);
        for (int i = from; i <= to; i++) {
            requestBase(i);
        }

        int page = pageAt((offsetY + getHeight() / 2f) / zoom);
        if (page != currentPage) {
            currentPage = page;
            if (listener != null) {
                listener.onPageChanged(page, count);
            }
        }
        scheduleSettle();
        invalidate();
    }

    private void requestBase(final int index) {
        if (pendingBases.contains(index) || failedBases.contains(index)
                || baseCache.get(index) != null) {
            return;
        }
        pendingBases.add(index);
        final int generation = layoutGeneration;
        int width = Math.max(1, Math.round(pageWidth[index] * baseScale[index]));
        int height = Math.max(1, Math.round(pageHeight[index] * baseScale[index]));
        pages.renderPage(index, width, height, new PdfPages.PageCallback() {
            @Override
            public void onPageRendered(Bitmap bitmap, boolean failed) {
                if (generation != layoutGeneration) {
                    return; // disegnata per un'impaginazione che non c'e' piu'
                }
                pendingBases.remove(index);
                if (bitmap != null) {
                    baseCache.put(index, bitmap);
                    invalidate();
                } else if (failed) {
                    // Resta bianca: ritentare darebbe lo stesso esito.
                    failedBases.add(index);
                } else if (index >= firstVisible - 1 && index <= lastVisible + 1) {
                    // Saltata mentre era fuori schermo, ma nel frattempo e' tornata utile.
                    requestBase(index);
                }
            }
        });
    }

    private void scheduleSettle() {
        removeCallbacks(settle);
        postDelayed(settle, SETTLE_DELAY_MS);
    }

    private void clearRegions() {
        regions.clear();
        regionGeneration++;
        if (pages != null) {
            pages.setRegionGeneration(regionGeneration);
        }
    }

    /**
     * A gesto fermo, chiede a risoluzione piena la parte visibile delle pagine che a questo zoom
     * la base non basta piu' a rendere nitide.
     */
    private void requestRegions() {
        if (!hasLayout() || firstVisible < 0) {
            return;
        }
        boolean animating = zoomAnimator != null && zoomAnimator.isRunning();
        if (!scroller.isFinished() || scaleGestures.isInProgress() || animating) {
            return; // il prossimo movimento la riprogrammera'
        }
        regionGeneration++;
        pages.setRegionGeneration(regionGeneration);
        final int generation = regionGeneration;
        final float requestZoom = zoom;
        int viewLeft = Math.round(offsetX);
        int viewTop = Math.round(offsetY);
        int viewRight = viewLeft + getWidth();
        int viewBottom = viewTop + getHeight();

        for (int i = firstVisible; i <= lastVisible; i++) {
            if (requestZoom <= baseScale[i] * 1.01f) {
                regions.remove(i); // a questo zoom la base e' gia' nitida
                continue;
            }
            float left = pageLeft[i] * requestZoom;
            float top = pageTop[i] * requestZoom;
            float right = left + pageWidth[i] * requestZoom;
            float bottom = top + pageHeight[i] * requestZoom;
            int l = Math.max(viewLeft, (int) Math.ceil(left));
            int t = Math.max(viewTop, (int) Math.ceil(top));
            int r = Math.min(viewRight, (int) Math.floor(right));
            int b = Math.min(viewBottom, (int) Math.floor(bottom));
            if (r - l < 1 || b - t < 1) {
                continue;
            }
            Region existing = regions.get(i);
            if (existing != null && existing.zoom == requestZoom
                    && existing.rect.contains(l, t, r, b)) {
                continue; // quella che c'e' copre gia' tutto il visibile
            }
            final Rect rect = new Rect(l, t, r, b);
            float pointsToPixels = pageWidth[i] * requestZoom / pageSizes[i].getWidth();
            Matrix transform = new Matrix();
            transform.setScale(pointsToPixels, pointsToPixels);
            transform.postTranslate(left - l, top - t);
            final int index = i;
            pages.renderRegion(i, generation, transform, rect.width(), rect.height(),
                    new PdfPages.RegionCallback() {
                        @Override
                        public void onRegionRendered(Bitmap bitmap) {
                            if (generation != regionGeneration || requestZoom != zoom) {
                                return; // nel frattempo e' cambiato lo zoom o la posizione
                            }
                            regions.put(index, new Region(requestZoom, rect, bitmap));
                            invalidate();
                        }
                    });
        }
    }
}
