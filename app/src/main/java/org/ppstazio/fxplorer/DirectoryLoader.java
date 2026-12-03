package org.ppstazio.fxplorer;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Legge il contenuto di una cartella fuori dal main thread e consegna il risultato
 * gia' filtrato e ordinato.
 *
 * Qui, in un unico punto, sono applicate due regole della specifica:
 * le voci il cui nome inizia per punto non vengono mai mostrate (in nessuna modalita'),
 * e il contatore di una cartella conta i suoi figli diretti con lo stesso filtro.
 */
final class DirectoryLoader {

    /** Esito della lettura: la lista, e se la cartella fosse leggibile o no. */
    interface Callback {
        void onLoaded(List<FsEntry> entries, boolean accessible);
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final EntryComparator comparator = new EntryComparator();
    private final HiddenItems hidden;

    DirectoryLoader(HiddenItems hidden) {
        this.hidden = hidden;
    }

    /**
     * @param fullPrune true per potare **tutto** l'elenco dei nascosti invece dei soli figli di
     *                  questa cartella. Lo chiedono l'avvio dell'app e la ricarica col
     *                  trascinamento; la potatura gira qui, sul thread di servizio, perche' deve
     *                  controllare l'esistenza di ogni percorso e non deve rallentare l'avvio.
     */
    void load(final File dir, final boolean fullPrune, final Callback callback) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                File[] children = dir.listFiles();
                if (children == null) {
                    deliver(callback, Collections.<FsEntry>emptyList(), false);
                    return;
                }
                // L'elenco e' riuscito, quindi i riferimenti orfani si possono togliere in
                // sicurezza: tutti quando lo chiede l'avvio o la ricarica, altrimenti solo
                // quelli dei figli di questa cartella.
                if (fullPrune) {
                    hidden.prune();
                } else {
                    hidden.pruneChildrenOf(dir);
                }

                boolean showHidden = hidden.isShowHidden();
                List<FsEntry> entries = new ArrayList<>(children.length);
                for (File child : children) {
                    if (isDotEntry(child.getName())) {
                        continue;
                    }
                    boolean isHidden = hidden.isHidden(child);
                    if (isHidden && !showHidden) {
                        continue;
                    }
                    boolean isDir = child.isDirectory();
                    boolean accessible = !isDir || !SystemPaths.isRestricted(child);
                    entries.add(new FsEntry(
                            child,
                            isDir,
                            accessible,
                            isDir && accessible ? visibleChildCount(child, showHidden) : 0,
                            isHidden,
                            isDir ? PreviewKind.NONE : PreviewKind.of(child.getName()),
                            child.lastModified(),
                            isDir ? 0L : child.length()));
                }
                Collections.sort(entries, comparator);
                deliver(callback, entries, true);
            }
        });
    }

    void shutdown() {
        worker.shutdownNow();
    }

    /**
     * Figli diretti di una cartella, escludendo le voci che iniziano per punto — e' la regola del
     * contatore, la stessa che usa il gestore file di sistema — e quelle marcate come nascoste
     * quando l'interruttore e' spento, cosi' il numero corrisponde a quello che si vede entrando.
     */
    private int visibleChildCount(File dir, boolean showHidden) {
        String[] names = dir.list();
        if (names == null) {
            return 0;
        }
        int count = 0;
        for (String name : names) {
            if (isDotEntry(name)) {
                continue;
            }
            if (!showHidden && hidden.isHidden(new File(dir, name))) {
                continue;
            }
            count++;
        }
        return count;
    }

    private static boolean isDotEntry(String name) {
        return name.startsWith(".");
    }

    private void deliver(final Callback callback, final List<FsEntry> entries,
                         final boolean accessible) {
        main.post(new Runnable() {
            @Override
            public void run() {
                callback.onLoaded(entries, accessible);
            }
        });
    }
}
