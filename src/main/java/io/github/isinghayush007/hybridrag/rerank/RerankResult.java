package io.github.isinghayush007.hybridrag.rerank;

import com.fasterxml.jackson.annotation.JsonProperty;

/** One reranked document: its original index in the request and Cohere's relevance score. */
public record RerankResult(int index, @JsonProperty("relevance_score") double relevanceScore) {
}