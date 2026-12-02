package de.fittrack.lib;

/**
 * Erkennt JPEG- und PNG-Bilder an ihrem Inhalt und liest Breite und Höhe aus dem Dateikopf.
 *
 * Für hochgeladene Profilbilder: Was hier nicht als JPEG oder PNG erkannt wird, speichert FitTrack nicht.
 * Bewusst ohne javax.imageio – das würde im Tomcat die AWT-Bibliotheken laden (auf dem Mac erscheint dann
 * ein Java-Symbol im Dock) und Bilder vollständig dekodieren, obwohl nur der Kopf gebraucht wird.
 *
 * @param type MIME-Typ: image/jpeg oder image/png
 */
public record ImageInfo(String type, int width, int height) {

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    /** Bildinformationen oder null, wenn die Daten kein gültiges JPEG oder PNG sind. */
    public static ImageInfo read(byte[] data) {
        if (data == null) return null;
        ImageInfo png = readPng(data);
        return png != null ? png : readJpeg(data);
    }

    private static int u8(byte[] data, int pos) {
        return data[pos] & 0xFF;
    }

    private static int u16(byte[] data, int pos) {
        return (u8(data, pos) << 8) | u8(data, pos + 1);
    }

    private static ImageInfo readPng(byte[] data) {
        // Signatur (8 Byte), dann der IHDR-Block: Länge (4), "IHDR" (4), Breite (4), Höhe (4)
        if (data.length < 33) return null;
        for (int i = 0; i < PNG_SIGNATURE.length; i++) if (data[i] != PNG_SIGNATURE[i]) return null;
        if (data[12] != 'I' || data[13] != 'H' || data[14] != 'D' || data[15] != 'R') return null;
        long width = ((long) u16(data, 16) << 16) | u16(data, 18);
        long height = ((long) u16(data, 20) << 16) | u16(data, 22);
        if (width < 1 || height < 1 || width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) return null;
        return new ImageInfo("image/png", (int) width, (int) height);
    }

    private static ImageInfo readJpeg(byte[] data) {
        // SOI (FF D8), danach Segmente "FF <Marker> <Länge 2 Byte> …" bis zum Bildkopf (SOF0–SOF15)
        if (data.length < 4 || u8(data, 0) != 0xFF || u8(data, 1) != 0xD8) return null;
        int pos = 2;
        while (pos + 3 < data.length) {
            if (u8(data, pos) != 0xFF) return null;
            int marker = u8(data, pos + 1);
            if (marker == 0xFF) { // Füllbyte
                pos += 1;
                continue;
            }
            pos += 2;
            // Marker ohne Länge: Neustart-Marker, TEM
            if ((marker >= 0xD0 && marker <= 0xD7) || marker == 0x01) continue;
            if (marker == 0xD8 || marker == 0xD9 || marker == 0xDA) return null; // kein Bildkopf vor den Bilddaten
            if (pos + 1 >= data.length) return null;
            int length = u16(data, pos);
            if (length < 2) return null;
            boolean frameHeader = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (frameHeader) {
                if (length < 7 || pos + 6 >= data.length) return null;
                int height = u16(data, pos + 3);
                int width = u16(data, pos + 5);
                if (width < 1 || height < 1) return null;
                return new ImageInfo("image/jpeg", width, height);
            }
            pos += length;
        }
        return null;
    }
}
