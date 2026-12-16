package it.belloworld.mercurygram;

import java.io.Closeable;
import java.io.IOException;

/** Closes a document even if its final bytes cannot be written. */
final class HanakoExportFinalizer {
    interface Finish<W> {
        void write(W writer) throws IOException;
    }

    private HanakoExportFinalizer() {
    }

    static <W extends Closeable> Throwable finish(Throwable primary, W writer, Finish<W> finish) {
        if (writer == null) return primary;
        try {
            finish.write(writer);
        } catch (Exception failure) {
            primary = record(primary, failure);
        }
        try {
            writer.close();
        } catch (Exception failure) {
            primary = record(primary, failure);
        }
        return primary;
    }

    private static Throwable record(Throwable primary, Throwable failure) {
        if (primary == null) return failure;
        if (primary != failure) primary.addSuppressed(failure);
        return primary;
    }
}
