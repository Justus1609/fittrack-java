package de.fittrack.db;

/** Fehler beim Datenbankzugriff (ungeprüft, damit Repositories schlank bleiben). */
public class DbException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DbException(String message, Throwable cause) {
        super(message, cause);
    }
}
