package io.github.isinghayush007.hybridrag.index.qdrant;

/**
 * Qdrant collection state used to prove that dense retrieval is backed by a real HNSW index.
 *
 * <p>{@code indexedVectorsCount} is the important signal: a collection can exist and report
 * {@code green} while Qdrant is still using its brute-force path. The HNSW graph is real once
 * Qdrant reports indexed vectors.
 */
public record QdrantCollectionStatus(
        String status,
        long pointsCount,
        long indexedVectorsCount,
        long vectorsCount,
        int hnswM,
        int hnswEfConstruct) {

    public QdrantCollectionStatus(String status, long pointsCount, long indexedVectorsCount) {
        this(status, pointsCount, indexedVectorsCount, 0, 0, 0);
    }

    public QdrantCollectionStatus(
            String status, long pointsCount, long indexedVectorsCount, int hnswM, int hnswEfConstruct) {
        this(status, pointsCount, indexedVectorsCount, 0, hnswM, hnswEfConstruct);
    }

    public long indexedVectors() {
        return indexedVectorsCount;
    }

    public long points() {
        return pointsCount;
    }

    public boolean isGreen() {
        return "green".equalsIgnoreCase(status);
    }

    public boolean hasIndexedVectors() {
        return indexedVectorsCount > 0;
    }

    /** Green collection with an actual HNSW index rather than only stored points. */
    public boolean isReady() {
        return isGreen() && hasIndexedVectors();
    }

    public boolean hnswReady() {
        return isReady();
    }

    public boolean isHnswReady() {
        return isReady();
    }

    public boolean ready() {
        return isReady();
    }

    /** True when every stored point is represented in the vector index. */
    public boolean isFullyIndexed() {
        return isReady() && pointsCount > 0 && indexedVectorsCount >= pointsCount;
    }
}