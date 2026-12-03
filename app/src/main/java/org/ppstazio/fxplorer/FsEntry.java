package org.ppstazio.fxplorer;

import java.io.File;

/**
 * Una voce del filesystem, già pronta per essere disegnata in una riga della lista.
 *
 * I dati costosi da ricavare (il conteggio dei figli di una cartella) vengono calcolati
 * una volta sola da {@link DirectoryLoader} su un thread di servizio e conservati qui,
 * perche' il binding della riga non deve mai toccare il disco.
 */
final class FsEntry {

    /** Il file o la cartella rappresentati da questa voce. */
    final File file;

    /** true se e' una cartella. Letto una volta sola: {@code File.isDirectory()} costa una stat. */
    final boolean directory;

    /**
     * false per le cartelle che Android protegge (Android/data e Android/obb): non si possono
     * ne' elencare ne' aprire, quindi non hanno un conteggio e non sono navigabili.
     */
    final boolean accessible;

    /**
     * Numero di figli diretti visibili. Significativo solo per le cartelle accessibili,
     * altrimenti 0.
     */
    final int childCount;

    /**
     * true se l'utente ha marcato questa voce come nascosta. Compare nella lista solo quando
     * l'interruttore "mostra oggetti nascosti" e' attivo, e in quel caso va distinta dalle altre.
     */
    final boolean hidden;

    /** Se questa voce puo' avere un'anteprima, e di che tipo. Per le cartelle sempre NONE. */
    final PreviewKind preview;

    /** Data di ultima modifica, in millisecondi. */
    final long lastModified;

    /** Dimensione in byte. Significativa solo per i file, altrimenti 0. */
    final long size;

    FsEntry(File file, boolean directory, boolean accessible, int childCount, boolean hidden,
            PreviewKind preview, long lastModified, long size) {
        this.file = file;
        this.directory = directory;
        this.accessible = accessible;
        this.childCount = childCount;
        this.hidden = hidden;
        this.preview = preview;
        this.lastModified = lastModified;
        this.size = size;
    }

    String getName() {
        return file.getName();
    }
}
