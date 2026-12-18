package org.ppstazio.fxplorer;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Tipo di file, per quel che serve alla lista: quale anteprima si puo' tentare oppure, per chi non
 * ne ha, quale icona mostrare. Foto, video e PDF hanno un'anteprima; gli APK un'icona propria; per
 * tutto il resto resta l'icona generica.
 *
 * Il riconoscimento avviene per estensione, con un elenco esplicito invece di
 * {@code MimeTypeMap}, cosi' l'insieme dei formati e' prevedibile e non dipende dalla ROM
 * del telefono: gli stessi file si comportano allo stesso modo sul OnePlus e sul Titan 2.
 */
enum PreviewKind {

    /** Nessuna anteprima: si mostra l'icona. */
    NONE,
    /** Immagine ferma. */
    IMAGE,
    /** Video: l'anteprima e' un fotogramma. */
    VIDEO,
    /** Documento PDF: l'anteprima e' la prima pagina, e il tocco lo apre nel visore interno. */
    PDF,
    /** Pacchetto di installazione: nessuna anteprima ma un'icona propria, e il tocco lo installa. */
    APK;

    private static final Set<String> IMAGE_EXTENSIONS = unmodifiableSetOf(
            "jpg", "jpeg", "jfif", "png", "gif", "bmp", "webp",
            "heic", "heif", "avif", "dng");

    private static final Set<String> VIDEO_EXTENSIONS = unmodifiableSetOf(
            "mp4", "m4v", "mkv", "webm", "3gp", "3gpp", "mov",
            "avi", "wmv", "flv", "ts", "mpg", "mpeg");

    /** Deduce dal nome del file quale anteprima si puo' tentare. */
    static PreviewKind of(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return NONE;
        }
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (IMAGE_EXTENSIONS.contains(extension)) {
            return IMAGE;
        }
        if (VIDEO_EXTENSIONS.contains(extension)) {
            return VIDEO;
        }
        if (extension.equals("pdf")) {
            return PDF;
        }
        if (extension.equals("apk")) {
            return APK;
        }
        return NONE;
    }

    /** true se per questo tipo si chiede un'anteprima, invece di mostrare un'icona fissa. */
    boolean hasThumbnail() {
        return this == IMAGE || this == VIDEO || this == PDF;
    }

    private static Set<String> unmodifiableSetOf(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
}
