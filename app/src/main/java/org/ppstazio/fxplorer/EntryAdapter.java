package org.ppstazio.fxplorer;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Disegna le righe della lista: a sinistra l'icona, o l'anteprima quando la voce e' una foto,
 * un video o un PDF; poi il nome e una riga secondaria con il dettaglio (numero di elementi per le
 * cartelle, dimensione e data per i file).
 */
final class EntryAdapter extends RecyclerView.Adapter<EntryAdapter.EntryHolder> {

    interface OnEntryClickListener {

        /** Apertura di una voce. Arriva solo quando la selezione non e' attiva. */
        void onEntryClick(FsEntry entry);

        /** La selezione e' cambiata: vanno aggiornati il titolo e i tasti della barra. */
        void onSelectionChanged();
    }

    /** Opacita' delle righe non apribili, perche' si veda che non sono utilizzabili. */
    private static final float DIMMED_ALPHA = 0.45f;

    private final List<FsEntry> entries = new ArrayList<>();
    private final OnEntryClickListener listener;
    private final ThumbnailLoader thumbnails;
    /** Data e ora di **ultima modifica**: Android non espone in modo affidabile la creazione. */
    private final SimpleDateFormat dateFormat =
            new SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.ITALIAN);

    /**
     * Percorsi selezionati. La selezione e' attiva finche' questo insieme non e' vuoto: non
     * serve un secondo stato, e togliendo l'ultima voce si esce dalla selezione da sola.
     */
    private final Set<String> selected = new HashSet<>();

    /**
     * Quando e' true la pressione lunga non seleziona nulla. Serve durante lo spostamento, dove
     * i tasti delle azioni sono nascosti e una selezione non avrebbe nessuna azione disponibile.
     */
    private boolean selectionLocked;

    EntryAdapter(OnEntryClickListener listener, ThumbnailLoader thumbnails) {
        this.listener = listener;
        this.thumbnails = thumbnails;
    }

    /** Sostituisce l'intero contenuto: si cambia cartella tutta in una volta, non per righe. */
    void setEntries(List<FsEntry> newEntries) {
        entries.clear();
        entries.addAll(newEntries);
        // Una lista nuova invalida la selezione: i percorsi selezionati erano quelli di prima.
        selected.clear();
        notifyDataSetChanged();
    }

    void setSelectionLocked(boolean locked) {
        if (selectionLocked == locked) {
            return;
        }
        selectionLocked = locked;
        notifyDataSetChanged();
    }

    boolean isSelectionActive() {
        return !selected.isEmpty();
    }

    int selectedCount() {
        return selected.size();
    }

    /** Le voci selezionate, nell'ordine in cui compaiono nella lista. */
    List<FsEntry> selectedEntries() {
        List<FsEntry> result = new ArrayList<>(selected.size());
        for (FsEntry entry : entries) {
            if (selected.contains(entry.file.getAbsolutePath())) {
                result.add(entry);
            }
        }
        return result;
    }

    /** true se non c'e' nessuna cartella fra le voci selezionate: si condividono solo i file. */
    boolean selectionIsOnlyFiles() {
        for (FsEntry entry : entries) {
            if (entry.directory && selected.contains(entry.file.getAbsolutePath())) {
                return false;
            }
        }
        return true;
    }

    void clearSelection() {
        if (selected.isEmpty()) {
            return;
        }
        selected.clear();
        notifyDataSetChanged();
        listener.onSelectionChanged();
    }

    private void toggleSelection(FsEntry entry, int position) {
        String path = entry.file.getAbsolutePath();
        if (!selected.remove(path)) {
            selected.add(path);
        }
        if (position != RecyclerView.NO_POSITION) {
            notifyItemChanged(position);
        }
        listener.onSelectionChanged();
    }

    @NonNull
    @Override
    public EntryHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.row_entry, parent, false);
        return new EntryHolder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull EntryHolder holder, int position) {
        holder.bind(entries.get(position));
    }

    @Override
    public int getItemCount() {
        return entries.size();
    }

    final class EntryHolder extends RecyclerView.ViewHolder implements ThumbnailLoader.Callback {

        private final ImageView icon;
        private final TextView name;
        private final TextView detail;
        private final TextView date;
        private final ImageView check;

        /** Tinta grigia delle icone, da rimettere quando la riga torna a mostrare un'icona. */
        private final ColorStateList iconTint;

        /** Tinta dell'icona degli APK: il verde del robot Android, come lo si riconosce ovunque. */
        private final ColorStateList apkTint;

        /** Anteprima che questa riga sta aspettando; null se non ne aspetta nessuna. */
        private String pendingKey;

        /** Tipo della voce in attesa: decide come l'anteprima occupa il riquadro. */
        private PreviewKind pendingKind;

        EntryHolder(View row) {
            super(row);
            icon = row.findViewById(R.id.entry_icon);
            name = row.findViewById(R.id.entry_name);
            detail = row.findViewById(R.id.entry_detail);
            date = row.findViewById(R.id.entry_date);
            check = row.findViewById(R.id.entry_check);
            iconTint = ImageViewCompat.getImageTintList(icon);
            apkTint = ContextCompat.getColorStateList(row.getContext(), R.color.apk_icon);
        }

        void bind(final FsEntry entry) {
            name.setText(entry.getName());
            // Corsivo per gli oggetti marcati come nascosti, visibili solo a interruttore acceso.
            // Va rimesso a NORMAL ogni volta, perche' le righe vengono riciclate.
            name.setTypeface(null, entry.hidden ? Typeface.ITALIC : Typeface.NORMAL);
            if (entry.directory) {
                // Le cartelle mostrano solo il contatore: la data non serve.
                detail.setText(entry.accessible
                        ? itemView.getResources().getQuantityString(
                                R.plurals.item_count, entry.childCount, entry.childCount)
                        : itemView.getResources().getString(R.string.count_unknown));
                date.setVisibility(View.GONE);
            } else {
                detail.setText(Formatter.formatFileSize(itemView.getContext(), entry.size));
                date.setText(dateFormat.format(new Date(entry.lastModified)));
                date.setVisibility(View.VISIBLE);
            }
            bindIcon(entry);
            boolean isSelected = selected.contains(entry.file.getAbsolutePath());
            itemView.setActivated(isSelected);
            check.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            // Una cartella protetta da Android non si apre e non si seleziona: non essendoci
            // modo di operare al suo interno, la riga resta spenta e non reagisce.
            itemView.setAlpha(entry.accessible ? 1f : DIMMED_ALPHA);
            itemView.setEnabled(entry.accessible);
            itemView.setOnClickListener(entry.accessible ? new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // Durante la selezione il tocco aggiunge e toglie, invece di aprire.
                    if (isSelectionActive()) {
                        toggleSelection(entry, getBindingAdapterPosition());
                    } else {
                        listener.onEntryClick(entry);
                    }
                }
            } : null);
            boolean canSelect = entry.accessible && !selectionLocked;
            itemView.setOnLongClickListener(canSelect ? new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    toggleSelection(entry, getBindingAdapterPosition());
                    return true;
                }
            } : null);
            itemView.setClickable(entry.accessible);
            itemView.setLongClickable(canSelect);
        }

        /**
         * Mette nel riquadro l'anteprima se e' gia' pronta, altrimenti l'icona come segnaposto
         * e la richiede. Il segnaposto serve anche a cancellare l'immagine della voce
         * precedente, perche' la riga viene riciclata.
         */
        private void bindIcon(FsEntry entry) {
            if (!entry.preview.hasThumbnail()) {
                pendingKey = null;
                showIcon(iconFor(entry), entry.preview == PreviewKind.APK ? apkTint : iconTint);
                return;
            }
            String key = ThumbnailLoader.keyOf(entry);
            Bitmap ready = thumbnails.cached(key);
            if (ready != null) {
                pendingKey = null;
                showThumbnail(ready, entry.preview);
                return;
            }
            showIcon(R.drawable.ic_file, iconTint);
            if (thumbnails.hasFailed(key)) {
                pendingKey = null;
                return;
            }
            pendingKey = key;
            pendingKind = entry.preview;
            thumbnails.request(entry, key, this);
        }

        @Override
        public void onThumbnailReady(String key, Bitmap thumbnail) {
            if (!key.equals(pendingKey)) {
                return; // la riga e' stata riciclata su un altro file
            }
            pendingKey = null;
            if (thumbnail != null) {
                showThumbnail(thumbnail, pendingKind);
            }
        }

        /** Icona fissa delle voci senza anteprima: cartella, APK o file generico. */
        private int iconFor(FsEntry entry) {
            if (entry.directory) {
                return R.drawable.ic_folder;
            }
            return entry.preview == PreviewKind.APK ? R.drawable.ic_apk : R.drawable.ic_file;
        }

        private void showIcon(int drawableRes, ColorStateList tint) {
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ImageViewCompat.setImageTintList(icon, tint);
            icon.setImageResource(drawableRes);
        }

        private void showThumbnail(Bitmap thumbnail, PreviewKind kind) {
            // Senza togliere la tinta, l'anteprima verrebbe dipinta di grigio.
            ImageViewCompat.setImageTintList(icon, null);
            // Foto e video riempiono il riquadro; di un PDF si vede la pagina intera, con la sua forma.
            icon.setScaleType(kind == PreviewKind.PDF
                    ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            icon.setImageBitmap(thumbnail);
        }
    }
}
