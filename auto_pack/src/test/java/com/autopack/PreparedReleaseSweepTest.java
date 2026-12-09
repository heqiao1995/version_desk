package com.autopack;

import com.autopack.service.PreparedReleaseStore;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Leftover workspaces from a killed process are removed only after they are clearly stale. */
class PreparedReleaseSweepTest {
    @Test void removesOnlyStaleAutoPackTemporariesAndKeepsRecentOrUnrelatedEntries() throws Exception {
        Path temp=Paths.get(System.getProperty("java.io.tmpdir"));String suffix=UUID.randomUUID().toString();
        Path stale=Files.createDirectory(temp.resolve("auto-pack-release-sweep-"+suffix));Files.write(stale.resolve("release.zip"),new byte[]{1});
        Path staleUpload=Files.write(temp.resolve("auto-pack-upload-sweep-"+suffix+".zip"),new byte[]{1});
        Path recent=Files.createDirectory(temp.resolve("auto-pack-release-recent-"+suffix));
        Path unrelated=Files.createDirectory(temp.resolve("other-sweep-"+suffix));
        FileTime old=FileTime.fromMillis(System.currentTimeMillis()-7L*60*60*1000);
        Files.setLastModifiedTime(stale,old);Files.setLastModifiedTime(staleUpload,old);Files.setLastModifiedTime(unrelated,old);
        PreparedReleaseStore store=new PreparedReleaseStore();
        try {
            store.sweepStale();
            assertFalse(Files.exists(stale));assertFalse(Files.exists(staleUpload));
            assertTrue(Files.isDirectory(recent));assertTrue(Files.isDirectory(unrelated));
        } finally {
            store.close();Files.deleteIfExists(recent);Files.deleteIfExists(unrelated);
            Files.deleteIfExists(stale.resolve("release.zip"));Files.deleteIfExists(stale);Files.deleteIfExists(staleUpload);
        }
    }
}
