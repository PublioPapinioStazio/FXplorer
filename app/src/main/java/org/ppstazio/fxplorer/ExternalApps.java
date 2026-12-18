package org.ppstazio.fxplorer;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import androidx.core.content.FileProvider;

import java.io.File;

/**
 * Passaggio dei file ad altri programmi.
 *
 * Da Android 7 un percorso {@code file://} non si puo' passare a un'altra app: verrebbe sollevata
 * un'eccezione. I file si offrono invece come indirizzi {@code content://} generati dal
 * FileProvider dichiarato nel manifest, con il permesso di lettura allegato all'intento e valido
 * solo per quell'operazione.
 */
final class ExternalApps {

    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";

    private ExternalApps() {
    }

    /**
     * Passa un APK al programma di installazione di sistema, che chiede conferma all'utente,
     * gestisce gli aggiornamenti e segnala da se' gli errori (firma diversa, versione piu' vecchia).
     * Niente selettore: l'installazione deve arrivare li', non a un'app qualsiasi.
     *
     * Va chiamato solo con l'autorizzazione "installa app sconosciute" gia' concessa: senza, il
     * programma di installazione rifiuterebbe la richiesta.
     *
     * @return false se l'installazione non si e' potuta avviare.
     */
    static boolean install(Activity activity, File apk) {
        Uri uri;
        try {
            uri = contentUriFor(activity, apk);
        } catch (IllegalArgumentException e) {
            Log.w(MainActivity.TAG, "APK non offribile all'installazione: " + apk.getAbsolutePath(), e);
            return false;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, APK_MIME_TYPE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            Log.w(MainActivity.TAG, "nessun programma di installazione disponibile", e);
            return false;
        }
    }

    /**
     * Indirizzo {@code content://} del file, servito dal FileProvider dell'app.
     *
     * @throws IllegalArgumentException se il file sta fuori dai percorsi dichiarati in
     *                                  {@code file_paths.xml}.
     */
    static Uri contentUriFor(Context context, File file) {
        return FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
    }

    /**
     * Propone all'utente le app in grado di aprire il file. Si usa sempre il selettore: chi sceglie
     * questa voce vuole un programma diverso dal visore interno, e un'app predefinita impostata in
     * passato lo scavalcherebbe senza chiedere.
     *
     * @return false se il file non si e' potuto offrire.
     */
    static boolean openWith(Activity activity, File file, String mimeType) {
        Uri uri;
        try {
            uri = contentUriFor(activity, file);
        } catch (IllegalArgumentException e) {
            Log.w(MainActivity.TAG, "non apribile con altre app: " + file.getAbsolutePath(), e);
            return false;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, mimeType);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.open_with)));
        return true;
    }
}
