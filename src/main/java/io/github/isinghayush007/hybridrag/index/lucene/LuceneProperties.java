package io.github.isinghayush007.hybridrag.index.lucene;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("rag.lucene")
public record LuceneProperties(@DefaultValue("./data/lucene") String path) {

    public LuceneProperties {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Lucene index path must not be blank");
        }
    }
}