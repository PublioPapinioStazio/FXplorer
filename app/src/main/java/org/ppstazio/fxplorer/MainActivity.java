package org.ppstazio.fxplorer;

import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Schermata unica di FXplorer: verifica il permesso di accesso a tutti i file, poi elenca
 * la cartella corrente della memoria interna e permette di scendere nelle sottocartelle
 * e di risalire col tasto indietro.
 */
public class MainActivity extends AppCompatActivity implements EntryAdapter.OnEntryClickListener {

    static final String TAG = "FXplorer";

    private final FileOperations operations = new FileOperations();
    private ThumbnailLoader thumbnails;

    /** Elenco privato degli oggetti nascosti; serve al loader, quindi si crea prima di lui. */
    private HiddenItems hidden;
    private DirectoryLoader loader;

    /**
     * Chiede che il prossimo caricamento poti **tutto** l'elenco dei nascosti invece dei soli
     * figli della cartella. Parte a true, cosi' la potatura completa gira all'avvio dell'app, e
     * viene rialzata dal trascinamento di ricarica. E' manutenzione interna: nessun avviso.
     */
    private boolean fullPruneRequested = true;

    /** Radice della memoria interna: unico volume gestito dall'app. */
    private File root;
    private File currentDir;

    /**
     * Voci in attesa di essere spostate. Sopravvive alla navigazione, perche' la destinazione si
     * scegli navigando: finche' non e' vuota la striscia in basso resta visibile.
     */
    private final List<File> pendingMove = new ArrayList<>();

    /**
     * APK da installare appena si torna dalle impostazioni con l'autorizzazione concessa. Si imposta
     * solo quando l'utente sceglie di aprirle, e al ritorno si azzera comunque: tornando senza aver
     * concesso nulla, l'installazione non deve partire piu' tardi per sorpresa.
     */
    private File pendingInstall;

    private View permissionPanel;
    private View listPanel;
    private TextView pathHeader;
    private TextView emptyMessage;
    private View moveBar;
    private View moveBarDivider;
    private TextView movePendingLabel;
    private Button moveHereButton;
    private SwipeRefreshLayout swipeRefresh;
    private EntryAdapter adapter;

    /** Opacita' delle icone dei tasti: quelle disabilitate non si schiariscono da sole. */
    private static final int ICON_ALPHA_ENABLED = 255;
    private static final int ICON_ALPHA_DISABLED = 90;

    /** Opacita' di un tasto testuale disabilitato, che con un colore fisso non si schiarisce. */
    private static final float DISABLED_ALPHA = 0.4f;

    /**
     * Tasto indietro: prima annulla la selezione, poi risale di un livello. Si usa il dispatcher
     * di AndroidX invece di {@code onBackPressed()} perche' quest'ultimo non viene piu' chiamato
     * quando la predictive back e' attiva: su Android 11 funzionerebbe comunque, sul Titan 2
     * (Android 16) no. Quando non c'e' selezione e siamo alla radice il callback e' disabilitato,
     * cosi' l'indietro chiude l'app come si aspetta l'utente.
     */
    private OnBackPressedCallback backCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setSupportActionBar((Toolbar) findViewById(R.id.toolbar));
        SystemBarInsets.apply(getWindow(), findViewById(R.id.root));

        root = Environment.getExternalStorageDirectory();
        currentDir = root;

        hidden = new HiddenItems(this, root);
        loader = new DirectoryLoader(hidden);

        permissionPanel = findViewById(R.id.permission_panel);
        listPanel = findViewById(R.id.list_panel);
        pathHeader = findViewById(R.id.path_header);
        emptyMessage = findViewById(R.id.empty_message);
        moveBar = findViewById(R.id.move_bar);
        moveBarDivider = findViewById(R.id.move_bar_divider);
        movePendingLabel = findViewById(R.id.move_pending_label);
        moveHereButton = findViewById(R.id.move_here);

        moveHereButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                moveHere();
            }
        });
        findViewById(R.id.move_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pendingMove.clear();
                refreshChrome();
            }
        });

        // Le anteprime si chiedono grandi quanto il riquadro in cui finiranno.
        thumbnails = new ThumbnailLoader(
                getResources().getDimensionPixelSize(R.dimen.entry_icon_size));
        adapter = new EntryAdapter(this, thumbnails);
        RecyclerView list = findViewById(R.id.entry_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);

        swipeRefresh = findViewById(R.id.swipe_refresh);
        swipeRefresh.setOnRefreshListener(new SwipeRefreshLayout.OnRefreshListener() {
            @Override
            public void onRefresh() {
                // La ricarica e' il momento giusto per riallineare anche l'elenco dei nascosti.
                fullPruneRequested = true;
                showDirectory(currentDir);
            }
        });
        // I colori dell'indicatore vanno dati come valori, non come attributi: si prendono dal
        // tema in uso, cosi' resta leggibile sia sul tema scuro sia su quello chiaro.
        swipeRefresh.setColorSchemeColors(
                themeColor(android.R.attr.textColorPrimary, Color.WHITE));
        // colorSurface e' dichiarato da Material, non dall'app: va qualificato, perche' con le
        // classi R non transitive la R dell'app contiene solo le proprie risorse.
        swipeRefresh.setProgressBackgroundColorSchemeColor(
                themeColor(com.google.android.material.R.attr.colorSurface, Color.DKGRAY));

        Button grant = findViewById(R.id.grant_button);
        grant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAllFilesAccessSettings();
            }
        });

        backCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (adapter.isSelectionActive()) {
                    adapter.clearSelection();
                    return;
                }
                if (!currentDir.equals(root)) {
                    File parent = currentDir.getParentFile();
                    showDirectory(parent != null ? parent : root);
                    return;
                }
                // Alla radice non c'e' piu' dove risalire: se uno spostamento e' in attesa
                // l'indietro lo annulla, invece di chiudere l'app lasciando in sospeso
                // un'operazione che l'utente credeva di poter abbandonare.
                pendingMove.clear();
                refreshChrome();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, backCallback);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Il permesso si concede fuori dall'app, quindi va riverificato a ogni ritorno in primo piano.
        boolean granted = Environment.isExternalStorageManager();
        permissionPanel.setVisibility(granted ? View.GONE : View.VISIBLE);
        listPanel.setVisibility(granted ? View.VISIBLE : View.GONE);
        if (granted) {
            showDirectory(currentDir);
        }
        // Ritorno dalle impostazioni aperte per autorizzare l'installazione delle app.
        if (pendingInstall != null) {
            File apk = pendingInstall;
            pendingInstall = null;
            if (getPackageManager().canRequestPackageInstalls()) {
                startInstall(apk);
            }
        }
    }

    @Override
    protected void onDestroy() {
        loader.shutdown();
        thumbnails.shutdown();
        operations.shutdown();
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        // Durante lo spostamento la barra e' dedicata a quello: i quattro tasti spariscono e
        // le uniche azioni disponibili sono quelle della striscia in basso.
        boolean moving = !pendingMove.isEmpty();
        setItemVisible(menu, R.id.action_delete, !moving);
        setItemVisible(menu, R.id.action_share, !moving);
        setItemVisible(menu, R.id.action_move, !moving);
        setItemVisible(menu, R.id.action_new_folder, !moving);
        setItemVisible(menu, R.id.action_toggle_hidden, !moving);
        setItemVisible(menu, R.id.action_show_hidden, !moving);
        if (moving) {
            return super.onPrepareOptionsMenu(menu);
        }

        List<FsEntry> selected = adapter.selectedEntries();
        MenuItem toggleHidden = menu.findItem(R.id.action_toggle_hidden);
        if (toggleHidden != null) {
            toggleHidden.setEnabled(!selected.isEmpty());
            toggleHidden.setTitle(hiddenActionTitle(selected));
        }
        MenuItem showHidden = menu.findItem(R.id.action_show_hidden);
        if (showHidden != null) {
            showHidden.setChecked(hidden.isShowHidden());
        }

        boolean hasSelection = adapter.isSelectionActive();
        // Una cartella protetta dal sistema non si elimina e non si sposta: dentro ha parti che
        // non si possono rimuovere, e agire sul resto distruggerebbe i vicini lasciandola in piedi.
        boolean changeable = hasSelection && !containsProtected(selected);
        setItemEnabled(menu, R.id.action_delete, changeable);
        setItemEnabled(menu, R.id.action_move, changeable);
        // La creazione di una cartella non dipende dalla selezione.
        setItemEnabled(menu, R.id.action_new_folder, true);
        // Le cartelle non si condividono: basta una fra le voci scelte perche' non si possa.
        setItemEnabled(menu, R.id.action_share, hasSelection && adapter.selectionIsOnlyFiles());
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.action_delete) {
            confirmDelete();
            return true;
        }
        if (item.getItemId() == R.id.action_move) {
            startMove();
            return true;
        }
        if (item.getItemId() == R.id.action_new_folder) {
            promptNewFolder();
            return true;
        }
        if (item.getItemId() == R.id.action_share) {
            shareSelection();
            return true;
        }
        if (item.getItemId() == R.id.action_toggle_hidden) {
            toggleHiddenForSelection();
            return true;
        }
        if (item.getItemId() == R.id.action_show_hidden) {
            hidden.setShowHidden(!hidden.isShowHidden());
            showDirectory(currentDir);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onSelectionChanged() {
        refreshChrome();
    }

    /**
     * Chiede conferma prima di eliminare. La conferma e' obbligatoria e non ha una scorciatoia:
     * l'eliminazione e' definitiva, quindi non esiste un percorso che la salti.
     */
    private void confirmDelete() {
        final List<FsEntry> targets = adapter.selectedEntries();
        if (targets.isEmpty()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(deleteConfirmTitle(targets))
                .setMessage(R.string.delete_warning_permanent)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        deleteNow(targets);
                    }
                })
                .show();
    }

    /** Con una voce sola la si nomina: cosi' si vede esattamente cosa si sta per perdere. */
    private String deleteConfirmTitle(List<FsEntry> targets) {
        if (targets.size() == 1) {
            return getString(R.string.delete_confirm_one, targets.get(0).getName());
        }
        return getResources().getQuantityString(
                R.plurals.delete_confirm_many, targets.size(), targets.size());
    }

    /**
     * Nasconde o rimostra le voci selezionate. La direzione e' quella dell'etichetta: se sono
     * tutte gia' nascoste le si rimostra, altrimenti le si nasconde.
     */
    private void toggleHiddenForSelection() {
        List<File> files = filesOf(adapter.selectedEntries());
        if (files.isEmpty()) {
            return;
        }
        if (hidden.allHidden(files)) {
            hidden.show(files);
        } else {
            hidden.hide(files);
        }
        showDirectory(currentDir);
    }

    /**
     * Etichetta della voce di menu: il verbo dipende dallo stato delle voci scelte, il
     * complemento dalla loro tipologia, come chiesto dall'utente.
     */
    private String hiddenActionTitle(List<FsEntry> selected) {
        int folders = 0;
        for (FsEntry entry : selected) {
            if (entry.directory) {
                folders++;
            }
        }
        int count = selected.size();
        int files = count - folders;
        String subject;
        if (count == 0) {
            // Voce spenta, ma l'etichetta si vede: "0 file" non vorrebbe dire niente.
            subject = getString(R.string.subject_objects_generic);
        } else if (count == 1) {
            subject = getString(folders == 1 ? R.string.subject_folder : R.string.subject_file);
        } else if (folders == 0) {
            subject = getResources().getQuantityString(R.plurals.subject_files, count, count);
        } else if (files == 0) {
            subject = getResources().getQuantityString(R.plurals.subject_folders, count, count);
        } else {
            subject = getResources().getQuantityString(R.plurals.subject_objects, count, count);
        }
        boolean reveal = hidden.allHidden(filesOf(selected));
        return getString(reveal ? R.string.hidden_reveal_action : R.string.hidden_hide_action,
                subject);
    }

    /** true se fra le voci scelte ce n'e' almeno una che il sistema non lascia modificare. */
    private static boolean containsProtected(List<FsEntry> entries) {
        for (FsEntry entry : entries) {
            if (SystemPaths.isProtectedFromChanges(entry.file)) {
                return true;
            }
        }
        return false;
    }

    /** I percorsi delle voci indicate: le operazioni lavorano su File, non su FsEntry. */
    private static List<File> filesOf(List<FsEntry> entries) {
        List<File> files = new ArrayList<>(entries.size());
        for (FsEntry entry : entries) {
            files.add(entry.file);
        }
        return files;
    }

    /**
     * Passa i file scelti a un altro programma. Solo file: il tasto e' spento se fra le voci
     * selezionate c'e' una cartella, e qui le si scartano comunque.
     *
     * I file si passano come indirizzi {@code content://}, con il permesso di lettura allegato
     * all'intento e valido solo per quella condivisione: vedi {@link ExternalApps}.
     */
    private void shareSelection() {
        List<FsEntry> selected = adapter.selectedEntries();
        ArrayList<Uri> uris = new ArrayList<>(selected.size());
        for (FsEntry entry : selected) {
            if (entry.directory) {
                continue;
            }
            try {
                uris.add(ExternalApps.contentUriFor(this, entry.file));
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "non condivisibile: " + entry.file.getAbsolutePath(), e);
            }
        }
        if (uris.isEmpty()) {
            toast(getString(R.string.share_failed));
            return;
        }
        String type = commonMimeType(selected);
        Log.d(TAG, "condivisione di " + uris.size() + " file, tipo dichiarato " + type);

        boolean single = uris.size() == 1;
        Intent intent = new Intent(single ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        intent.setType(type);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (single) {
            intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        startActivity(Intent.createChooser(intent, getString(R.string.action_share)));
    }

    /**
     * Tipo da dichiarare nell'intento: se i file sono tutti dello stesso tipo si usa quello, se
     * appartengono almeno allo stesso genere si usa il genere (per esempio {@code image/*}), e
     * in mancanza di entrambi si lascia aperto. Un tipo piu' preciso fa proporre all'utente i
     * programmi giusti invece di tutti.
     */
    private static String commonMimeType(List<FsEntry> entries) {
        String exact = null;
        String family = null;
        boolean first = true;
        for (FsEntry entry : entries) {
            if (entry.directory) {
                continue;
            }
            String type = mimeTypeOf(entry.getName());
            String currentFamily = familyOf(type);
            if (first) {
                exact = type;
                family = currentFamily;
                first = false;
            } else {
                if (exact != null && !exact.equals(type)) {
                    exact = null;
                }
                if (family != null && !family.equals(currentFamily)) {
                    family = null;
                }
            }
        }
        if (exact != null) {
            return exact;
        }
        return family != null ? family + "/*" : "*/*";
    }

    /**
     * Qui si usa {@code MimeTypeMap} del sistema, e non l'elenco di estensioni di
     * {@link PreviewKind}: a decidere il tipo dichiarato serve la copertura piu' ampia
     * possibile, e un tipo mancante peggiora solo l'elenco dei programmi proposti.
     */
    private static String mimeTypeOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    fileName.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (type != null) {
                return type;
            }
        }
        return "*/*";
    }

    private static String familyOf(String mimeType) {
        int slash = mimeType.indexOf('/');
        return slash > 0 ? mimeType.substring(0, slash) : "*";
    }

    /**
     * Chiede il nome della cartella da creare. Il tasto di conferma resta spento finche' il nome
     * non e' utilizzabile, e sotto al campo compare il motivo: cosi' non si scopre il problema
     * solo dopo aver premuto. Si annulla con il tasto di annullamento o toccando fuori.
     */
    private void promptNewFolder() {
        final File parent = currentDir;
        View content = getLayoutInflater().inflate(R.layout.dialog_new_folder, null);
        final EditText nameField = content.findViewById(R.id.new_folder_name);
        final TextView errorLabel = content.findViewById(R.id.new_folder_error);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.action_new_folder)
                .setView(content)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.new_folder_create, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        createFolder(parent, nameField.getText().toString().trim());
                    }
                })
                .create();

        Window window = dialog.getWindow();
        if (window != null) {
            // Il campo e' l'unica cosa da fare in questa finestra: la tastiera si apre subito.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();

        final Button create = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        create.setEnabled(false);
        nameField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                FileOperations.NameCheck check = FileOperations.checkNewFolderName(
                        text.toString().trim(), parent);
                create.setEnabled(check == FileOperations.NameCheck.OK);
                Integer reason = reasonFor(check);
                if (reason == null) {
                    errorLabel.setVisibility(View.GONE);
                } else {
                    errorLabel.setText(reason);
                    errorLabel.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    /** Il messaggio da mostrare sotto al campo, oppure null se non c'e' nulla da spiegare. */
    private static Integer reasonFor(FileOperations.NameCheck check) {
        switch (check) {
            case ILLEGAL:
                return R.string.new_folder_error_illegal;
            case LEADING_DOT:
                return R.string.new_folder_error_leading_dot;
            case ALREADY_EXISTS:
                return R.string.new_folder_error_exists;
            default:
                // OK non ha nulla da dire, e con il campo vuoto basta il tasto spento.
                return null;
        }
    }

    private void createFolder(File parent, final String name) {
        operations.createFolder(parent, name, new FileOperations.Callback() {
            @Override
            public void onFinished(FileOperations.Result result) {
                Log.d(TAG, "cartella '" + name + "': "
                        + (result.done() > 0 ? "creata" : "non creata"));
                if (result.done() == 0) {
                    toast(getString(R.string.new_folder_failed));
                }
                showDirectory(currentDir);
            }
        });
    }

    /**
     * Primo tempo dello spostamento: le voci selezionate passano in attesa e la selezione si
     * svuota. La destinazione si scegliera' navigando, e si conferma con la striscia in basso.
     */
    private void startMove() {
        List<FsEntry> selected = adapter.selectedEntries();
        if (selected.isEmpty()) {
            return;
        }
        pendingMove.clear();
        pendingMove.addAll(filesOf(selected));
        // clearSelection avvisa la schermata, che da' alla striscia il suo aspetto aggiornato.
        adapter.clearSelection();
    }

    /** Secondo tempo: le voci in attesa finiscono nella cartella che si sta guardando. */
    private void moveHere() {
        if (pendingMove.isEmpty()) {
            return;
        }
        List<File> sources = new ArrayList<>(pendingMove);
        final File destination = currentDir;
        pendingMove.clear();
        refreshChrome();
        operations.moveAll(sources, destination, new FileOperations.Callback() {
            @Override
            public void onFinished(FileOperations.Result result) {
                Log.d(TAG, "spostati " + result.done() + ", saltati per nome già presente "
                        + result.skippedExisting + ", non spostati " + result.failed);
                // I riferimenti degli oggetti nascosti seguono lo spostamento, cosi' restano
                // nascosti anche a destinazione. Solo per quelli davvero spostati.
                for (File moved : result.succeeded) {
                    hidden.onMoved(moved, new File(destination, moved.getName()));
                }
                // A esito pieno non si dice nulla: le righe che compaiono sono la conferma.
                if (result.skippedExisting > 0) {
                    toast(getResources().getQuantityString(R.plurals.move_skipped_existing,
                            result.skippedExisting, result.skippedExisting));
                }
                if (result.failed > 0) {
                    toast(getResources().getQuantityString(R.plurals.move_failed,
                            result.failed, result.failed));
                }
                showDirectory(currentDir);
            }
        });
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void deleteNow(List<FsEntry> targets) {
        operations.deleteAll(filesOf(targets), new FileOperations.Callback() {
            @Override
            public void onFinished(FileOperations.Result result) {
                Log.d(TAG, "eliminati " + result.done() + ", non eliminati " + result.failed);
                // Cio' che non esiste piu' non ha senso restare nell'elenco dei nascosti.
                hidden.onDeleted(result.succeeded);
                if (result.failed > 0) {
                    // A esito pieno non si dice nulla: le righe che spariscono sono la conferma.
                    Toast.makeText(MainActivity.this, getResources().getQuantityString(
                            R.plurals.delete_failed, result.failed, result.failed),
                            Toast.LENGTH_LONG).show();
                }
                showDirectory(currentDir);
            }
        });
    }

    @Override
    public void onEntryClick(FsEntry entry) {
        if (entry.directory) {
            // Le cartelle protette da Android non si aprono: non essendoci modo di operare al loro
            // interno, entrarci non avrebbe scopo. La lista non le rende nemmeno cliccabili.
            if (entry.accessible) {
                showDirectory(entry.file);
            }
            return;
        }
        // Fra i file, per ora, solo i PDF si aprono, nel visore interno, e solo gli APK si
        // installano. Agli altri non e' ancora associata alcuna azione.
        if (entry.preview == PreviewKind.PDF) {
            openPdf(entry.file);
        } else if (entry.preview == PreviewKind.APK) {
            installApk(entry.file);
        }
    }

    /**
     * Installa un APK con il programma di installazione di sistema. Se FXplorer non e' ancora
     * autorizzato a installare app sconosciute, prima lo spiega e porta alle impostazioni; al
     * ritorno, se l'autorizzazione c'e', l'installazione parte da sola (vedi {@link #onResume()}).
     */
    private void installApk(final File apk) {
        if (getPackageManager().canRequestPackageInstalls()) {
            startInstall(apk);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.install_permission_title)
                .setMessage(R.string.install_permission_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.install_permission_open,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                pendingInstall = apk;
                                openUnknownSourcesSettings();
                            }
                        })
                .show();
    }

    private void startInstall(File apk) {
        Log.d(TAG, "installazione di " + apk.getAbsolutePath());
        if (!ExternalApps.install(this, apk)) {
            toast(getString(R.string.install_failed));
        }
    }

    private void openPdf(File file) {
        Intent intent = new Intent(this, PdfViewerActivity.class);
        intent.putExtra(PdfViewerActivity.EXTRA_PATH, file.getAbsolutePath());
        startActivity(intent);
    }

    /** Carica e mostra una cartella, aggiornando percorso in testata, stato vuoto e tasto indietro. */
    private void showDirectory(final File dir) {
        currentDir = dir;
        pathHeader.setText(describePath(dir));
        refreshChrome();
        boolean fullPrune = fullPruneRequested;
        fullPruneRequested = false;
        loader.load(dir, fullPrune, new DirectoryLoader.Callback() {
            @Override
            public void onLoaded(List<FsEntry> entries, boolean accessible) {
                if (!dir.equals(currentDir)) {
                    return; // l'utente ha gia' cambiato cartella: risultato obsoleto
                }
                adapter.setEntries(entries);
                // setEntries azzera la selezione, quindi titolo e tasti vanno rifatti.
                refreshChrome();
                // Vale anche per un caricamento non chiesto col trascinamento: e' innocuo.
                swipeRefresh.setRefreshing(false);
                if (!accessible) {
                    emptyMessage.setText(R.string.folder_not_accessible);
                    emptyMessage.setVisibility(View.VISIBLE);
                } else if (entries.isEmpty()) {
                    emptyMessage.setText(R.string.folder_empty);
                    emptyMessage.setVisibility(View.VISIBLE);
                } else {
                    emptyMessage.setVisibility(View.GONE);
                }
                Log.d(TAG, "cartella " + dir.getAbsolutePath() + ": " + entries.size()
                        + " voci, accessibile=" + accessible);
            }
        });
    }

    /**
     * Riallinea la barra allo stato corrente: il titolo dice quante voci sono selezionate, i
     * tasti si abilitano di conseguenza e l'indietro serve o alla selezione o alla risalita.
     */
    private void refreshChrome() {
        boolean moving = !pendingMove.isEmpty();
        int count = adapter.selectedCount();
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            if (moving) {
                bar.setTitle(italic(getString(R.string.move_mode_title)));
            } else if (count > 0) {
                bar.setTitle(getResources().getQuantityString(
                        R.plurals.selected_count, count, count));
            } else {
                bar.setTitle(getString(R.string.app_name));
            }
        }
        invalidateOptionsMenu();
        // L'indietro serve anche alla radice quando c'e' uno spostamento in attesa: li' lo annulla.
        backCallback.setEnabled(count > 0 || moving || !currentDir.equals(root));
        // Durante lo spostamento i quattro tasti sono nascosti: una selezione non avrebbe piu'
        // nessuna azione a disposizione, quindi si blocca anche la pressione lunga.
        adapter.setSelectionLocked(moving);
        moveBar.setVisibility(moving ? View.VISIBLE : View.GONE);
        moveBarDivider.setVisibility(moving ? View.VISIBLE : View.GONE);
        if (moving) {
            movePendingLabel.setText(getResources().getQuantityString(
                    R.plurals.move_pending, pendingMove.size(), pendingMove.size()));
            // Meglio un tasto spento che uno spostamento che fallisce dopo la pressione: qui si
            // escludono la cartella di partenza e le cartelle dentro se stesse.
            boolean allowed = FileOperations.canMoveInto(pendingMove, currentDir);
            moveHereButton.setEnabled(allowed);
            moveHereButton.setAlpha(allowed ? 1f : DISABLED_ALPHA);
        }
    }

    /** Risolve un attributo di colore del tema nel valore effettivo. */
    private int themeColor(int attr, int fallback) {
        TypedArray values = obtainStyledAttributes(new int[]{attr});
        try {
            return values.getColor(0, fallback);
        } finally {
            values.recycle();
        }
    }

    /** Il titolo della barra in corsivo, per distinguere a colpo d'occhio la fase di spostamento. */
    private static CharSequence italic(String text) {
        SpannableString styled = new SpannableString(text);
        styled.setSpan(new StyleSpan(Typeface.ITALIC), 0, styled.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    private void setItemVisible(Menu menu, int itemId, boolean visible) {
        MenuItem item = menu.findItem(itemId);
        if (item != null) {
            item.setVisible(visible);
        }
    }

    private void setItemEnabled(Menu menu, int itemId, boolean enabled) {
        MenuItem item = menu.findItem(itemId);
        if (item == null) {
            return;
        }
        item.setEnabled(enabled);
        Drawable icon = item.getIcon();
        if (icon != null) {
            // I vettori sono bianchi: prima la barra era sempre scura e andava bene, ora che sta
            // su colorSurface vanno tinti col colore del testo, o in tema chiaro sparirebbero.
            DrawableCompat.setTint(icon, themeColor(android.R.attr.textColorPrimary, Color.WHITE));
            icon.setAlpha(enabled ? ICON_ALPHA_ENABLED : ICON_ALPHA_DISABLED);
        }
    }

    /** Percorso da mostrare in testata: la radice si chiama "Memoria interna", non col suo path. */
    private String describePath(File dir) {
        String label = getString(R.string.internal_storage);
        String rootPath = root.getAbsolutePath();
        String path = dir.getAbsolutePath();
        if (path.equals(rootPath)) {
            return label;
        }
        if (path.startsWith(rootPath + "/")) {
            return label + " / " + path.substring(rootPath.length() + 1).replace("/", " / ");
        }
        return path;
    }

    private void openAllFilesAccessSettings() {
        Intent forThisApp = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(forThisApp);
        } catch (Exception e) {
            // Su qualche ROM la schermata per la singola app non esiste: si apre l'elenco generale.
            Log.w(TAG, "schermata permesso per singola app non disponibile", e);
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    /** Schermata "installa app sconosciute" di FXplorer, o l'elenco generale se manca. */
    private void openUnknownSourcesSettings() {
        Intent forThisApp = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(forThisApp);
        } catch (Exception e) {
            Log.w(TAG, "schermata app sconosciute per singola app non disponibile", e);
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
        }
    }
}
