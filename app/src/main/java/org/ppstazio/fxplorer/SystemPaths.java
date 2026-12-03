package org.ppstazio.fxplorer;

import android.os.Environment;

import java.io.File;

/**
 * Le cartelle che Android protegge, e cosa si puo' farci.
 *
 * Da Android 11 {@code Android/data} e {@code Android/obb} non sono accessibili a nessuna app,
 * nemmeno con il permesso di accesso a tutti i file. Da questo discendono **due domande diverse**,
 * ed e' il motivo per cui stanno qui invece che sparse: una riguarda la lettura, l'altra la
 * modifica, e confonderle costa dati.
 */
final class SystemPaths {

    private SystemPaths() {
    }

    /**
     * true se il percorso non e' leggibile: e' {@code Android/data}, {@code Android/obb} o
     * qualcosa al loro interno. Serve all'elenco per mostrare "cartella non accessibile" invece
     * di una lista vuota, e per non renderle apribili.
     */
    static boolean isRestricted(File path) {
        String candidate = path.getAbsolutePath();
        for (String forbidden : forbiddenRoots()) {
            if (isAtOrBelow(candidate, forbidden)) {
                return true;
            }
        }
        return false;
    }

    /**
     * true se il percorso non si puo' eliminare ne' spostare: o e' una delle cartelle protette,
     * **oppure le contiene** — cioe' e' la cartella {@code Android}.
     *
     * Il motivo e' concreto: eliminare {@code Android} farebbe fallire la rimozione di
     * {@code data} e {@code obb}, che restano, ma nel frattempo svuoterebbe per intero
     * {@code Android/media}, che invece e' scrivibile e contiene i file delle applicazioni.
     * L'utente si vedrebbe segnalare un fallimento **dopo** aver perso i dati.
     */
    static boolean isProtectedFromChanges(File path) {
        String candidate = path.getAbsolutePath();
        for (String forbidden : forbiddenRoots()) {
            if (isAtOrBelow(candidate, forbidden) || isAtOrBelow(forbidden, candidate)) {
                return true;
            }
        }
        return false;
    }

    private static String[] forbiddenRoots() {
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        return new String[]{root + "/Android/data", root + "/Android/obb"};
    }

    /** true se {@code path} e' {@code ancestor} oppure si trova al suo interno. */
    private static boolean isAtOrBelow(String path, String ancestor) {
        return path.equals(ancestor) || path.startsWith(ancestor + File.separator);
    }
}
