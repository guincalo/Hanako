package it.belloworld.mercurygram;

import org.junit.Test;

import java.io.Closeable;
import java.io.IOException;

import static org.junit.Assert.*;

public class HanakoExportFinalizerTest {
    private static final class Document implements Closeable {
        int closeCalls;
        int footerCalls;
        final IOException footerFailure;
        final IOException closeFailure;

        Document(IOException footerFailure, IOException closeFailure) {
            this.footerFailure = footerFailure;
            this.closeFailure = closeFailure;
        }

        void finish() throws IOException {
            ++footerCalls;
            if (footerFailure != null) throw footerFailure;
        }

        @Override public void close() throws IOException {
            ++closeCalls;
            if (closeFailure != null) throw closeFailure;
        }
    }

    @Test
    public void successfulCompletionFinishesAndClosesEachWriter() {
        Document json = new Document(null, null);
        Document html = new Document(null, null);
        Throwable result = HanakoExportFinalizer.finish(null, json, Document::finish);
        assertNull(HanakoExportFinalizer.finish(result, html, Document::finish));
        assertEquals(1, json.footerCalls);
        assertEquals(1, html.footerCalls);
        assertEquals(1, json.closeCalls);
        assertEquals(1, html.closeCalls);
    }

    @Test
    public void footerFailurePreventsSuccessAndDoesNotSkipCloseOrOtherWriter() {
        IOException fullDisk = new IOException("fixture cannot write final bytes");
        Document json = new Document(fullDisk, null);
        Document html = new Document(null, null);
        Throwable error = HanakoExportFinalizer.finish(null, json, Document::finish);
        assertSame(fullDisk, HanakoExportFinalizer.finish(error, html, Document::finish));
        assertEquals(1, json.closeCalls);
        assertEquals(1, html.footerCalls);
        assertEquals(1, html.closeCalls);
    }

    @Test
    public void providerFailureOnCloseIsAnExportError() {
        IOException failedCommit = new IOException("fixture provider could not close");
        Document writer = new Document(null, failedCommit);
        assertSame(failedCommit, HanakoExportFinalizer.finish(null, writer, Document::finish));
    }

    @Test
    public void earlierExportErrorKeepsPriorityAndRecordsBothCleanupFailures() {
        IOException earlier = new IOException("fixture export interrupted during write");
        IOException footer = new IOException("fixture footer failure");
        IOException close = new IOException("fixture close failure");
        assertSame(earlier, HanakoExportFinalizer.finish(earlier, new Document(footer, close), Document::finish));
        assertArrayEquals(new Throwable[]{footer, close}, earlier.getSuppressed());
    }

    @Test
    public void sameFailureFromFooterAndCloseIsNotSelfSuppressed() {
        IOException same = new IOException("fixture provider failed");
        assertSame(same, HanakoExportFinalizer.finish(null, new Document(same, same), Document::finish));
        assertEquals(0, same.getSuppressed().length);
    }
}
