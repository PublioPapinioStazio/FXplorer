package org.ppstazio.fxplorer;

import android.view.View;
import android.view.Window;

import androidx.core.graphics.Insets;
import androidx.core.view.OnApplyWindowInsetsListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Scosta il contenuto dalle barre di sistema. Vale per tutte le schermate dell'app.
 *
 * Da Android 15 il sistema **impone** alle app con targetSdk alto di disegnare sotto le barre,
 * e su Android 16 non si puo' rinunciare: senza questo, sul Titan 2 l'intestazione del percorso
 * finiva interamente dietro la barra di stato e la prima riga dell'elenco spariva sotto la barra
 * dell'app. Su Android 11 il sistema riservava ancora lo spazio da se', quindi lo stesso APK si
 * comportava in due modi diversi.
 *
 * Qui si dichiara il disegno a tutto schermo **su entrambi** e si applicano i margini a mano: un
 * solo comportamento, e nessuna misura scritta a mano nel codice — le da' il sistema.
 */
final class SystemBarInsets {

    private SystemBarInsets() {
    }

    /** @param root la radice del layout della schermata, che riceve i margini come padding. */
    static void apply(Window window, View root) {
        WindowCompat.setDecorFitsSystemWindows(window, false);
        ViewCompat.setOnApplyWindowInsetsListener(root, new OnApplyWindowInsetsListener() {
            @Override
            public WindowInsetsCompat onApplyWindowInsets(View view, WindowInsetsCompat insets) {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            }
        });
    }
}
