package io.github.isinghayush007.hybridrag.evaluation;

import java.time.LocalDate;
import java.util.List;

/**
 * Pinned evaluation corpus: one dataset version containing sources and their local pages.
 *
 * <p>A source is identified by {@code product@productVersion}. Each page records the public URL,
 * its corpus-relative local filename, and the SHA-256 of the downloaded bytes.
 */
public record CorpusManifest(String datasetVersion, List<Source> sources) {

    public CorpusManifest {
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    public int pageCount() {
        return sources.stream().mapToInt(source -> source.pages().size()).sum();
    }

    public record Source(
            String product,
            String productVersion,
            List<String> sourceUrls,
            LocalDate retrievalDate,
            String license,
            String reuseTerms,
            List<Page> pages) {

        public Source {
            sourceUrls = sourceUrls == null ? List.of() : List.copyOf(sourceUrls);
            pages = pages == null ? List.of() : List.copyOf(pages);
        }

        public String sourceKey() {
            return product + "@" + productVersion;
        }
    }

    public record Page(String url, String file, String sha256) {
    }
}