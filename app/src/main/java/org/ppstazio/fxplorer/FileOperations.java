package org.ppstazio.fxplorer;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Operazioni sul filesystem eseguite fuori dal main thread: eliminazione, spostamento e
 * creazione di cartelle.
 *
 * L'eliminazione e' **definitiva**: non esiste un cestino da cui recuperare, per scelta di
 * progetto. Per questo la conferma dell'utente e' obbligatoria e va chiesta da chi invoca,
 * prima di arrivare qui.
 */
final class FileOperations {

    /** Esito di un'operazione su piu' voci. */
    static final class Result {

        /**
         * Le voci di partenza su cui l'operazione e' riuscita. Non e' solo un conteggio perche'
         * chi chiama deve sapere **quali**: serve a far seguire i riferimenti degli oggetti
         * nascosti, che altrimenti resterebbero attaccati a percorsi non piu' validi.
         */
        final List<File> succeeded;

        /** Voci su cui l'operazione e' fallita; restano dove sono. */
        final int failed;

        /**
         * Voci saltate perche' nella destinazione esisteva gia' quel nome. Vale solo per lo
         * spostamento; l'eliminazione lascia questo contatore a zero.
         */
        final int skippedExisting;

        Result(List<File> succeeded, int failed, int skippedExisting) {
            this.succeeded = succeeded;
            this.failed = failed;
            this.skippedExisting = skippedExisting;
        }

        int done() {
            return succeeded.size();
        }
    }

    interface Callback {
        void onFinished(Result result);
    }

    /** Perche' un nome proposto per una cartella nuova non va bene. */
    enum NameCheck {

        /** Si puo' usare. */
        OK,
        /** Campo vuoto: il tasto di conferma resta spento, senza bisogno di spiegazioni. */
        EMPTY,
        /** Contiene una barra, oppure e' "." o ".." — nomi che il filesystem riserva a se'. */
        ILLEGAL,
        /**
         * Comincia per punto. Il nome sarebbe valido per Android, ma FXplorer non mostra mai le
         * voci che iniziano per punto: la cartella verrebbe creata e sparirebbe subito, e
         * l'utente non avrebbe modo di raggiungerla.
         */
        LEADING_DOT,
        /** Nella cartella corrente esiste gia' un file o una cartella con quel nome. */
        ALREADY_EXISTS
    }

    /**
     * Verifica un nome proposto per una cartella nuova. Serve alla finestra di dialogo per
     * tenere spento il tasto di conferma e spiegare il motivo mentre si scrive.
     *
     * Non si tenta di indovinare tutti i caratteri che il filesystem rifiuta: si escludono solo
     * quelli certamente invalidi, e se la creazione fallisce comunque lo si dice all'utente.
     */
    static NameCheck checkNewFolderName(String name, File parent) {
        if (name.isEmpty()) {
            return NameCheck.EMPTY;
        }
        if (name.equals(".") || name.equals("..") || name.indexOf('/') >= 0) {
            return NameCheck.ILLEGAL;
        }
        if (name.startsWith(".")) {
            return NameCheck.LEADING_DOT;
        }
        // Una sola stat, quindi si puo' chiamare a ogni tasto premuto.
        if (new File(parent, name).exists()) {
            return NameCheck.ALREADY_EXISTS;
        }
        return NameCheck.OK;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    /**
     * Elimina definitivamente le voci indicate; le cartelle con tutto il loro contenuto.
     * Il callback arriva sul main thread anche se qualcosa e' andato storto.
     */
    void deleteAll(final List<File> targets, final Callback callback) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                List<File> done = new ArrayList<>(targets.size());
                int failed = 0;
                for (File target : targets) {
                    if (SystemPaths.isProtectedFromChanges(target)) {
                        // Non si tocca nulla: dentro c'e' roba non eliminabile, e cancellare il
                        // resto lascerebbe la cartella in piedi dopo aver distrutto i vicini.
                        failed++;
                        Log.w(MainActivity.TAG, "protetta dal sistema, non eliminata: "
                                + target.getAbsolutePath());
                    } else if (deleteRecursively(target)) {
                        done.add(target);
                    } else {
                        failed++;
                        Log.w(MainActivity.TAG, "non eliminato: " + target.getAbsolutePath());
                    }
                }
                deliver(callback, new Result(done, failed, 0));
            }
        });
    }

    /**
     * Sposta le voci indicate nella cartella di destinazione.
     *
     * Si usa {@link File#renameTo(File)} e non una copia seguita da cancellazione: l'app lavora
     * su un solo volume (la memoria interna), quindi la rinomina e' immediata anche per una
     * cartella da diversi GB e non esiste il rischio di restare con una copia a meta'. Se la
     * rinomina non riesce, la voce resta esattamente dov'era.
     *
     * Se nella destinazione esiste gia' quel nome la voce viene **saltata**: non si sovrascrive
     * nulla, perche' e' l'utente a dover decidere cosa fare del file che c'e' gia'.
     */
    void moveAll(final List<File> sources, final File destination, final Callback callback) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                List<File> done = new ArrayList<>(sources.size());
                int failed = 0;
                int skipped = 0;
                for (File source : sources) {
                    if (SystemPaths.isProtectedFromChanges(source)) {
                        failed++;
                        Log.w(MainActivity.TAG, "protetta dal sistema, non spostata: "
                                + source.getAbsolutePath());
                        continue;
                    }
                    File target = new File(destination, source.getName());
                    if (target.exists()) {
                        skipped++;
                        Log.w(MainActivity.TAG, "nome gia' presente in destinazione, non spostato: "
                                + target.getAbsolutePath());
                    } else if (source.renameTo(target)) {
                        done.add(source);
                    } else {
                        failed++;
                        Log.w(MainActivity.TAG, "non spostato: " + source.getAbsolutePath());
                    }
                }
                deliver(callback, new Result(done, failed, skipped));
            }
        });
    }

    /**
     * Crea una cartella dentro {@code parent}. Il nome va verificato prima con
     * {@link #checkNewFolderName(String, File)}: qui si tenta e si riferisce l'esito.
     */
    void createFolder(final File parent, final String name, final Callback callback) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                File folder = new File(parent, name);
                boolean created = folder.mkdir();
                if (!created) {
                    Log.w(MainActivity.TAG, "cartella non creata: " + folder.getAbsolutePath());
                }
                deliver(callback, new Result(
                        created ? Collections.singletonList(folder) : Collections.<File>emptyList(),
                        created ? 0 : 1,
                        0));
            }
        });
    }

    /**
     * Dice se quella cartella puo' ricevere queste voci. Serve alla schermata per tenere
     * **spento** il tasto di conferma, invece di far fallire lo spostamento dopo la pressione.
     *
     * Sono escluse due situazioni: la destinazione e' la cartella in cui le voci si trovano
     * gia' (non ci sarebbe nulla da fare), oppure e' una cartella che si sta spostando o una
     * sua discendente — spostare una cartella dentro se stessa distruggerebbe l'albero.
     */
    static boolean canMoveInto(List<File> sources, File destination) {
        if (sources.isEmpty() || !destination.isDirectory()) {
            return false;
        }
        for (File source : sources) {
            File parent = source.getParentFile();
            if (parent != null && parent.equals(destination)) {
                return false;
            }
            if (source.isDirectory() && isAtOrBelow(destination, source)) {
                return false;
            }
        }
        return true;
    }

    /** true se {@code candidate} e' {@code ancestor} oppure si trova al suo interno. */
    private static boolean isAtOrBelow(File candidate, File ancestor) {
        String path = candidate.getAbsolutePath();
        String root = ancestor.getAbsolutePath();
        return path.equals(root) || path.startsWith(root + File.separator);
    }

    void shutdown() {
        worker.shutdownNow();
    }

    private void deliver(final Callback callback, final Result result) {
        main.post(new Runnable() {
            @Override
            public void run() {
                callback.onFinished(result);
            }
        });
    }

    /**
     * Svuota e cancella un percorso. Vengono eliminati **anche i figli che iniziano per punto**:
     * l'app non li mostra, ma una cartella non si puo' rimuovere lasciandoli dentro, e l'utente
     * si aspetta che eliminare una cartella la faccia sparire per intero.
     *
     * @return true se alla fine il percorso non esiste piu'.
     */
    private static boolean deleteRecursively(File target) {
        if (isWalkableDirectory(target)) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return target.delete() || !target.exists();
    }

    /**
     * Una cartella vera, non un collegamento: in un collegamento non si scende, si cancella il
     * collegamento stesso. Altrimenti si finirebbe per svuotare la cartella puntata, che l'utente
     * non ha chiesto di toccare.
     */
    private static boolean isWalkableDirectory(File target) {
        return target.isDirectory() && !Files.isSymbolicLink(target.toPath());
    }
}
