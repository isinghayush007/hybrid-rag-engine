package io.github.isinghayush007.hybridrag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ReciprocalRankFusionTest {

    private final ReciprocalRankFusion fusion = new ReciprocalRankFusion();

    @Test
    void fusesOverlappingRankingsWithRankBasedScores() {
        List<FusedChunk> fused = fusion.fuse(List.of(
                List.of("a", "b", "c"),
                List.of("b", "c", "d")), 60, 20);

        assertThat(fused).extracting(FusedChunk::chunkId).containsExactly("b", "c", "a", "d");
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12));
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 63 + 1.0 / 62, within(1e-12));
        assertThat(fused.get(2).score()).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(fused.get(3).score()).isCloseTo(1.0 / 63, within(1e-12));
    }

    @Test
    void fusesDisjointRankingsIntoOneOrdering() {
        List<FusedChunk> fused = fusion.fuse(List.of(
                List.of("a", "b"),
                List.of("c", "d")), 60, 20);

        assertThat(fused).extracting(FusedChunk::chunkId).containsExactly("a", "c", "b", "d");
    }

    @Test
    void breaksEqualScoreTiesByChunkIdAscending() {
        List<FusedChunk> fused = fusion.fuse(List.of(
                List.of("a", "b"),
                List.of("b", "a")), 60, 20);

        assertThat(fused).extracting(FusedChunk::chunkId).containsExactly("a", "b");
        assertThat(fused.get(0).score()).isEqualTo(fused.get(1).score());
    }

    @Test
    void truncatesToLimitAfterSorting() {
        List<FusedChunk> fused = fusion.fuse(List.of(
                List.of("a", "b", "c"),
                List.of("b", "c", "a")), 60, 2);

        assertThat(fused).extracting(FusedChunk::chunkId).containsExactly("b", "a");
    }

    @Test
    void returnsEmptyListForNullEmptyOrBlankRankings() {
        assertThat(fusion.fuse(null)).isEmpty();
        assertThat(fusion.fuse(List.of())).isEmpty();
        assertThat(fusion.fuse(List.<List<String>>of(List.of(), List.of()))).isEmpty();
    }

    @Test
    void rejectsInvalidK() {
        assertThatThrownBy(() -> fusion.fuse(List.of(List.of("a")), 0, 20))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("k");
        assertThatThrownBy(() -> fusion.fuse(List.of(List.of("a")), -1, 20))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidLimit() {
        assertThatThrownBy(() -> fusion.fuse(List.of(List.of("a")), 60, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("limit");
        assertThatThrownBy(() -> fusion.fuse(List.of(List.of("a")), 60, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void honorsExplicitK() {
        List<FusedChunk> fused = fusion.fuse(List.of(
                List.of("a"),
                List.of("a")), 1, 20);

        assertThat(fused).hasSize(1);
        assertThat(fused.getFirst().score()).isCloseTo(1.0, within(1e-12));
    }

    @Test
    void defaultOverloadUsesK60AndLimit20() {
        List<String> ranking = IntStream.range(0, 25)
                .mapToObj(index -> "chunk-" + index)
                .toList();

        List<FusedChunk> fused = fusion.fuse(List.of(ranking));

        assertThat(fused).hasSize(20);
        assertThat(fused.getFirst().chunkId()).isEqualTo("chunk-0");
        assertThat(fused.getFirst().score()).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(fused.getLast().chunkId()).isEqualTo("chunk-19");
    }
}