package org.ppstazio.fxplorer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Elenco privato degli oggetti che l'utente ha marcato come nascosti, piu' l'interruttore che
 * decide se mostrarli.
 *
 * L'informazione sta **solo qui**: i file sul disco non vengono mai toccati, perche' rinominarli
 * aggiungendo un punto li renderebbe irraggiungibili per le applicazioni che li usano. Il prezzo
 * di questa scelta e' che un programma esterno che sposta o rinomina un oggetto nascosto lascia
 * un riferimento orfano; per questo esistono le potature, e per questo l'app tiene dietro alle
 * proprie operazioni con {@link #onMoved(File, File)} e {@link #onDeleted(List)}.
 *
 * {@link DirectoryLoader} interroga questa classe dal proprio thread di servizio, quindi tutti
 * gli accessi sono sincronizzati.
 */
final class HiddenItems {

    private static final String PREFS_NAME = "fxplorer";
    private static final String KEY_PATHS = "hidden_paths";
    private static final String KEY_SHOW = "show_hidden";

    private final SharedPreferences prefs;
    private final Set<String> paths;
    private final File root;
    private boolean showHidden;

    HiddenItems(Context context, File root) {
        this.root = root;
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        // getStringSet restituisce un insieme che non va modificato: se ne tiene una copia.
        paths = new HashSet<>(prefs.getStringSet(KEY_PATHS, new HashSet<String>()));
        showHidden = prefs.getBoolean(KEY_SHOW, false);
        Log.d(MainActivity.TAG, "elenco nascosti: " + paths.size()
                + " riferimenti, mostra nascosti=" + showHidden);
    }

    synchronized boolean isHidden(File file) {
        return paths.contains(file.getAbsolutePath());
    }

    synchronized boolean isShowHidden() {
        return showHidden;
    }

    synchronized void setShowHidden(boolean show) {
        showHidden = show;
        prefs.edit().putBoolean(KEY_SHOW, show).apply();
        Log.d(MainActivity.TAG, "mostra nascosti=" + show);
    }

    /**
     * true se tutte le voci indicate sono gia' nascoste: e' quello che decide se la voce di menu
     * dice "Mostra" o "Nascondi". Con un elenco vuoto ritorna false.
     */
    synchronized boolean allHidden(List<File> files) {
        if (files.isEmpty()) {
            return false;
        }
        for (File file : files) {
            if (!paths.contains(file.getAbsolutePath())) {
                return false;
            }
        }
        return true;
    }

    synchronized void hide(List<File> files) {
        for (File file : files) {
            paths.add(file.getAbsolutePath());
        }
        save("nascosti " + files.size());
    }

    synchronized void show(List<File> files) {
        for (File file : files) {
            paths.remove(file.getAbsolutePath());
        }
        save("resi visibili " + files.size());
    }

    /**
     * Fa seguire il riferimento all'oggetto spostato, cosi' resta nascosto anche a destinazione.
     * Se l'oggetto e' una cartella si aggiornano anche i riferimenti a cio' che conteneva.
     */
    synchronized void onMoved(File from, File to) {
        String oldRoot = from.getAbsolutePath();
        String newRoot = to.getAbsolutePath();
        Set<String> updated = new HashSet<>(paths.size());
        boolean changed = false;
        for (String path : paths) {
            if (path.equals(oldRoot)) {
                updated.add(newRoot);
                changed = true;
            } else if (path.startsWith(oldRoot + File.separator)) {
                updated.add(newRoot + path.substring(oldRoot.length()));
                changed = true;
            } else {
                updated.add(path);
            }
        }
        if (changed) {
            paths.clear();
            paths.addAll(updated);
            save("riferimenti seguiti dopo lo spostamento");
        }
    }

    /**
     * Toglie i riferimenti a cio' che e' stato eliminato. Per una cartella si toglie anche
     * quello che conteneva, perche' l'eliminazione porta via tutto.
     */
    synchronized void onDeleted(List<File> files) {
        boolean changed = false;
        for (File file : files) {
            changed |= removeSubtree(file.getAbsolutePath());
        }
        if (changed) {
            save("riferimenti rimossi dopo l'eliminazione");
        }
    }

    /**
     * Toglie i riferimenti a percorsi che non esistono piu' fra i **figli diretti** di
     * {@code dir}. Va chiamata solo dopo un elenco riuscito: su una cartella momentaneamente
     * illeggibile cancellerebbe riferimenti validi.
     */
    synchronized int pruneChildrenOf(File dir) {
        int removed = removeMissing(dir);
        if (removed > 0) {
            save("potati " + removed + " riferimenti orfani in " + dir.getName());
        }
        return removed;
    }

    /**
     * Toglie tutti i riferimenti a percorsi che non esistono piu'. Gira all'avvio dell'app e a
     * ogni ricarica col trascinamento, senza dire niente all'utente: e' manutenzione interna.
     *
     * **Guardia indispensabile**: se la radice della memoria non e' leggibile — permesso
     * revocato, memoria non disponibile — {@code exists()} risponderebbe false per **ogni**
     * percorso e l'intero elenco verrebbe azzerato. In quel caso non si pota nulla.
     */
    synchronized int prune() {
        if (!root.isDirectory()) {
            Log.w(MainActivity.TAG, "potatura saltata: la radice non e' leggibile");
            return 0;
        }
        int removed = removeMissing(null);
        if (removed > 0) {
            save("potati " + removed + " riferimenti orfani in tutto l'elenco");
        }
        return removed;
    }

    synchronized int size() {
        return paths.size();
    }

    /**
     * @param onlyChildrenOf se non null, si esaminano solo i figli diretti di quella cartella.
     * @return quanti riferimenti sono stati rimossi.
     */
    private int removeMissing(File onlyChildrenOf) {
        String parentPath = onlyChildrenOf == null ? null : onlyChildrenOf.getAbsolutePath();
        int removed = 0;
        Iterator<String> each = paths.iterator();
        while (each.hasNext()) {
            File candidate = new File(each.next());
            if (parentPath != null) {
                File parent = candidate.getParentFile();
                if (parent == null || !parent.getAbsolutePath().equals(parentPath)) {
                    continue;
                }
            }
            if (!candidate.exists()) {
                each.remove();
                removed++;
            }
        }
        return removed;
    }

    private boolean removeSubtree(String root) {
        boolean changed = false;
        Iterator<String> each = paths.iterator();
        while (each.hasNext()) {
            String path = each.next();
            if (path.equals(root) || path.startsWith(root + File.separator)) {
                each.remove();
                changed = true;
            }
        }
        return changed;
    }

    private void save(String why) {
        // Si salva una copia: l'insieme di lavoro resta modificabile solo da qui.
        prefs.edit().putStringSet(KEY_PATHS, new HashSet<>(paths)).apply();
        Log.d(MainActivity.TAG, "elenco nascosti: " + why + ", ora " + paths.size() + " riferimenti");
    }
}
