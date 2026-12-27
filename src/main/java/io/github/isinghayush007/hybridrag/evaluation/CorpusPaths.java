package io.github.isinghayush007.hybridrag.evaluation;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.function.Function;

/** Validation for corpus-relative local filenames shared by the manifest and materializer. */
final class CorpusPaths {

    private CorpusPaths() {
    }

    static String requireSafeRelativeFile(
            String file, Function<String, RuntimeException> failure) {
        if (file == null || file.isBlank()) {
            throw failure.apply("local filename must not be blank");
        }
        if (file.indexOf('\\') >= 0 || file.indexOf('\0') >= 0) {
            throw failure.apply("local filename must use forward slashes: '" + file + "'");
        }
        Path path;
        try {
            path = Path.of(file);
        } catch (InvalidPathException error) {
            throw failure.apply("local filename is not a valid path: '" + file + "'");
        }
        if (path.isAbsolute()) {
            throw failure.apply("local filename must be relative: '" + file + "'");
        }
        for (Path segment : path) {
            String value = segment.toString();
            if (value.isEmpty() || value.equals(".") || value.equals("..")) {
                throw failure.apply("local filename must not contain '.' or '..' segments: '" + file + "'");
            }
        }
        if (!path.normalize().toString().equals(file)) {
            throw failure.apply("local filename must be normalized: '" + file + "'");
        }
        return file;
    }
}