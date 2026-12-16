package it.belloworld.mercurygram;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class HanakoHistoryMediaTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void actualLimitIncludesTheExactSize() throws Exception {
        File source = folder.newFile("source");
        byte[] content = {1, 2, 3, 4};
        Files.write(source.toPath(), content);
        File saved = new File(folder.getRoot(), "saved");
        assertFalse(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(source)), saved, 3));
        assertFalse(saved.exists());
        assertTrue(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(source)), saved, 4));
        assertArrayEquals(content, Files.readAllBytes(saved.toPath()));
        assertFalse(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(source)), saved, 3));
    }

    @Test
    public void changedSizeDoesNotLeavePartialCopy() throws Exception {
        Method copy = MgHistoryMedia.class.getDeclaredMethod("copyStream", File.class, File.class, File.class, long.class);
        copy.setAccessible(true);
        File source = folder.newFile("source");
        Files.write(source.toPath(), new byte[]{1, 2, 3, 4});
        File saved = new File(folder.getRoot(), "saved");
        // Initial file length may be stale in either direction by the time copy starts.
        for (long expected : new long[]{3, 5}) {
            assertFalse((Boolean) copy.invoke(null, source, null, saved, expected));
            assertFalse(saved.exists());
            assertFalse(new File(saved.getPath() + ".tmp").exists());
        }
    }

    @Test
    public void emptySourcesAndDirectoriesAreNotMedia() throws Exception {
        File empty = folder.newFile("empty");
        File directory = folder.newFolder("directory");
        File saved = new File(folder.getRoot(), "saved");
        assertFalse(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(empty, directory)), saved, -1));
        assertFalse(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(empty)), directory, -1));
        assertFalse(saved.exists());

        folder.newFolder("directory.enc");
        File valid = folder.newFile("valid");
        byte[] content = {1, 2, 3};
        Files.write(valid.toPath(), content);
        assertTrue(MgHistoryMedia.copyFirst(new ArrayList<>(List.of(empty, directory, valid)), saved, 3));
        assertArrayEquals(content, Files.readAllBytes(saved.toPath()));
    }
}
