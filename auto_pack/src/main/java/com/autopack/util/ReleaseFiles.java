package com.autopack.util;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class ReleaseFiles {
    private ReleaseFiles() { }
    public static void deleteTree(Path directory) throws IOException {
        if (directory == null || !Files.exists(directory)) return;
        List<Path> paths;
        try (Stream<Path> stream = Files.walk(directory)) { paths = stream.sorted(Comparator.reverseOrder()).collect(Collectors.toList()); }
        IOException failure = null;
        for (Path path : paths) try { Files.deleteIfExists(path); } catch (IOException ex) { failure = ex; }
        if (failure != null) throw failure;
    }
}
