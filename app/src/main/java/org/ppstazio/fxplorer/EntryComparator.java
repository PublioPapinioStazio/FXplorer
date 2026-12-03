package org.ppstazio.fxplorer;

import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;

/**
 * Ordine di visualizzazione, fissato dalla specifica e non modificabile dall'utente:
 * <ol>
 *   <li>le cartelle prima dei file;</li>
 *   <li>a parita', ordine alfabetico crescente A-Z senza distinzione fra maiuscole e
 *       minuscole, con un {@link Collator} italiano perche' le lettere accentate finiscano
 *       accanto alla lettera base e non in fondo;</li>
 *   <li>i gruppi di cifre sono confrontati per <b>valore</b> e non carattere per carattere
 *       (ordine naturale), quindi "2" viene prima di "10" e "file9" prima di "file100";
 *       e dove un nome ha una cifra e l'altro una lettera, la cifra viene prima.</li>
 * </ol>
 */
final class EntryComparator implements Comparator<FsEntry> {

    private final Collator collator;

    EntryComparator() {
        collator = Collator.getInstance(Locale.ITALIAN);
        // SECONDARY: ignora maiuscole/minuscole ma tiene conto degli accenti.
        collator.setStrength(Collator.SECONDARY);
    }

    @Override
    public int compare(FsEntry a, FsEntry b) {
        if (a.directory != b.directory) {
            return a.directory ? -1 : 1;
        }
        return compareNatural(a.getName(), b.getName());
    }

    /**
     * Confronta due nomi scorrendoli a gruppi: i gruppi di cifre per valore numerico, quelli
     * di testo con il collator. Se in una stessa posizione un nome ha una cifra e l'altro no,
     * vince la cifra: e' la regola "prima i numeri, poi le lettere".
     */
    private int compareNatural(String a, String b) {
        int ia = 0;
        int ib = 0;
        while (ia < a.length() && ib < b.length()) {
            boolean digitA = isDigit(a.charAt(ia));
            boolean digitB = isDigit(b.charAt(ib));
            if (digitA != digitB) {
                return digitA ? -1 : 1;
            }
            int endA = runEnd(a, ia, digitA);
            int endB = runEnd(b, ib, digitB);
            int cmp = digitA
                    ? compareNumbers(a, ia, endA, b, ib, endB)
                    : collator.compare(a.substring(ia, endA), b.substring(ib, endB));
            if (cmp != 0) {
                return cmp;
            }
            ia = endA;
            ib = endB;
        }
        // Uno dei due nomi e' finito: il piu' corto viene prima.
        return (a.length() - ia) - (b.length() - ib);
    }

    /** Fine del gruppo che inizia in {@code from}: tutte cifre, oppure tutto cio' che non lo e'. */
    private static int runEnd(String s, int from, boolean digits) {
        int i = from;
        while (i < s.length() && isDigit(s.charAt(i)) == digits) {
            i++;
        }
        return i;
    }

    /**
     * Confronta due gruppi di cifre per valore, senza convertirli in numero: i nomi dei file
     * possono contenere sequenze piu' lunghe di qualsiasi intero. Gli zeri iniziali non
     * contano per il valore, ma a parita' di valore chi ne ha meno viene prima.
     */
    private static int compareNumbers(String a, int startA, int endA,
                                      String b, int startB, int endB) {
        int firstA = skipZeros(a, startA, endA);
        int firstB = skipZeros(b, startB, endB);
        int digitsA = endA - firstA;
        int digitsB = endB - firstB;
        if (digitsA != digitsB) {
            return digitsA - digitsB;
        }
        for (int i = 0; i < digitsA; i++) {
            int cmp = a.charAt(firstA + i) - b.charAt(firstB + i);
            if (cmp != 0) {
                return cmp;
            }
        }
        return (firstA - startA) - (firstB - startB);
    }

    private static int skipZeros(String s, int from, int end) {
        int i = from;
        while (i < end && s.charAt(i) == '0') {
            i++;
        }
        return i;
    }

    /**
     * Solo le cifre ASCII: {@code Character.isDigit} accetta anche cifre di altri alfabeti,
     * che non si possono confrontare per differenza di codice.
     */
    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }
}
