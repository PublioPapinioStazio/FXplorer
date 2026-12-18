package org.ppstazio.fxplorer;

import android.os.Bundle;
import android.util.Log;
import android.util.Size;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import java.io.File;

/**
 * Visore dei PDF: le pagine si scorrono in continuo e si ingrandiscono con due dita o con il
 * doppio tocco. Nella barra ci sono il nome del file e la pagina corrente.
 *
 * Usa il motore PDF di Android, senza librerie: non offre ricerca, selezione del testo ne' link, e
 * non apre i documenti protetti da password. Per tutto questo c'e' la voce "Apri con altra app",
 * sempre disponibile anche quando il documento non si apre.
 */
public class PdfViewerActivity extends AppCompatActivity {

    /** Percorso assoluto del PDF da mostrare. */
    static final String EXTRA_PATH = "org.ppstazio.fxplorer.extra.PDF_PATH";

    private static final String STATE_POSITION = "pdf_position";
    private static final String PDF_MIME_TYPE = "application/pdf";

    private File file;
    private PdfPages pages;
    private PdfScrollView pdfView;

    /** Punto di lettura da ripristinare, finche' il documento non e' ancora a schermo. */
    private float savedPosition;
    private boolean documentShown;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pdf_viewer);
        setSupportActionBar((Toolbar) findViewById(R.id.toolbar));
        SystemBarInsets.apply(getWindow(), findViewById(R.id.root));

        String path = getIntent().getStringExtra(EXTRA_PATH);
        if (path == null) {
            finish();
            return;
        }
        file = new File(path);
        if (savedInstanceState != null) {
            savedPosition = savedInstanceState.getFloat(STATE_POSITION, 0f);
        }

        final ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.setDisplayHomeAsUpEnabled(true);
            bar.setTitle(file.getName());
        }

        pdfView = findViewById(R.id.pdf_view);
        final View progress = findViewById(R.id.pdf_progress);
        final TextView message = findViewById(R.id.pdf_message);

        pdfView.setPageListener(new PdfScrollView.PageListener() {
            @Override
            public void onPageChanged(int page, int count) {
                if (bar != null) {
                    bar.setSubtitle(getString(R.string.pdf_page_indicator, page + 1, count));
                }
            }
        });

        pages = new PdfPages();
        pages.open(file, new PdfPages.OpenCallback() {
            @Override
            public void onOpened(Size[] pageSizes) {
                Log.d(MainActivity.TAG, "PDF aperto: " + file.getName() + ", "
                        + pageSizes.length + " pagine");
                progress.setVisibility(View.GONE);
                pdfView.setDocument(pages, pageSizes, savedPosition);
                documentShown = true;
            }

            @Override
            public void onFailed(PdfPages.Failure failure) {
                progress.setVisibility(View.GONE);
                pdfView.setVisibility(View.GONE);
                message.setText(messageFor(failure));
                message.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putFloat(STATE_POSITION, documentShown ? pdfView.getPosition() : savedPosition);
    }

    @Override
    protected void onDestroy() {
        if (pages != null) {
            pages.close();
        }
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.pdf_viewer, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == R.id.action_open_with) {
            if (!ExternalApps.openWith(this, file, PDF_MIME_TYPE)) {
                Toast.makeText(this, R.string.open_with_failed, Toast.LENGTH_LONG).show();
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private static int messageFor(PdfPages.Failure failure) {
        switch (failure) {
            case PASSWORD:
                return R.string.pdf_error_password;
            case EMPTY:
                return R.string.pdf_error_empty;
            default:
                return R.string.pdf_error_open;
        }
    }
}
