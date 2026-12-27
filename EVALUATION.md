# Evaluation guide and results

This document describes the repeatable way to evaluate the hybrid RAG service and
records the first keyless retrieval run. The evaluation loads the pinned corpus
into the service's stores, runs the selected retrievers, and compares their
top-10 chunks with the versioned golden labels.

## Recommended evaluation strategy

Use two tiers:

1. **Fast retrieval regression (no API keys).** Run BM25-only retrieval against
   the golden set. This is deterministic, has no provider cost, and catches
   parser, chunking, ingestion, and ranking regressions.
2. **Full release evaluation (hosted APIs).** Run dense, hybrid RRF, hybrid
   RRF + Cohere, and the Claude answer path with `--repeat 3`. Use the repeated
   runs to establish noise before introducing any quality gate. The answer
   judge is an offline evaluation step only; it is not in `/v1/ask`.

Do not treat a single full run as a quality gate. Retrieval quality, answer
quality, latency, and cost need to be compared against a saved baseline from
the same corpus and configuration.

## Versioned inputs

| Input | Location | Contents |
| --- | --- | --- |
| Corpus manifest | `evaluation/corpus-v1.json` | 478 pinned pages: 128 Spring Boot 3.4.13 and 350 PostgreSQL 16 pages, with URLs and SHA-256 checksums |
| Golden seed | `evaluation/golden-seed-v1.jsonl` | 100 questions: 60 direct factual, 20 multi-section, 10 exact identifier, 10 unanswerable |
| Heading projection | `evaluation/golden-heading.jsonl` | Gold chunk IDs for the production heading-aware layout (5,485 chunks) |
| Fixed projection | `evaluation/golden-fixed.jsonl` | Gold chunk IDs for the isolated fixed-size baseline (3,884 chunks) |
| Projection manifest | `evaluation/golden-manifest.json` | Corpus/config hashes and per-projection hashes/counts |

There are 90 answerable and 10 unanswerable questions. Multi-section questions
have at least two gold chunks in both layouts. Unanswerable questions have no
gold answer or gold chunks; they are used by the answer path's abstention
metrics, not by retrieval recall.

The original 50/20/10/10 category split in the design sums to 90. The versioned
set uses 60/20/10/10 so the total is 100 and 90 questions are answerable.

Downloaded third-party pages stay under the ignored `data/evaluation/corpus`
directory. Only the manifest, seed, and derived gold projections are committed.

## Run the keyless retrieval evaluation

Prerequisites are JDK 21, Maven, Docker, and the corpus files.

```bash
# Download and checksum-verify the pinned corpus.
python3 scripts/fetch-evaluation-corpus.py --manifest evaluation/corpus-v1.json

# PostgreSQL is required for the registry. Qdrant is only needed for dense modes.
docker compose up -d --wait

# Three deterministic BM25-only repeats; no API keys required.
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
./scripts/run-evaluation.sh \
  --retrieval-only \
  --retrievers bm25 \
  --repeat 3 \
  --rebuild-index
```

To validate the committed projections without running an evaluation:

```bash
./scripts/run-evaluation.sh --verify-golden
```

Reports are written to `data/evaluation/output`:

- `repeat-N.json` and `repeat-N.md` for each repeat
- `noise-summary.json` and `noise-summary.md` across repeats

The runner exits nonzero for setup problems such as a missing corpus, checksum
mismatch, invalid gold IDs, unavailable required infrastructure, or missing
credentials for a selected hosted mode.

## Run the full hosted evaluation

Dense, hybrid, rerank, and answer evaluation require hosted providers. Export
the keys in the shell that runs Maven, then confirm the paid run explicitly:

```bash
export OPENAI_API_KEY=...
export COHERE_API_KEY=...
export ANTHROPIC_API_KEY=...

./scripts/run-evaluation.sh \
  --full \
  --confirm-paid \
  --repeat 3 \
  --rebuild-index
```

Configure `rag.evaluation.model-prices` for the pinned answer and judge models
and set the configured Cohere per-query charge. Missing prices for a paid model
that was used fail the run instead of reporting a false zero cost.
Answer-generation cost is reported separately from the offline judge cost.

The manual GitHub Actions workflow `.github/workflows/evaluation.yml` runs the
same pipeline with repository secrets. It is `workflow_dispatch` only and never
runs on pull requests.

## Metrics

| Metric | Meaning |
| --- | --- |
| Recall@10 | Fraction of gold chunks retrieved in the top 10 |
| nDCG@10 | Rank-aware gain with binary relevance, discounted by log2 of rank |
| ANN Recall@10 | Overlap between Qdrant HNSW top 10 and exact-search top 10 |
| Citation accuracy | Distinct cited chunks that are gold / distinct cited chunks, aggregated only for `ANSWERED` rows |
| Answer correctness | Offline Claude-judge score for produced answers that were judged; N/A when no judgment was made |
| Faithfulness | Offline Claude-judge score for produced answers against their context |
| Abstention accuracy | Correct answer-vs-abstain decisions over questions that reached the answer stage |
| p50/p95 latency | Median and 95th-percentile per-question latency |
| Estimated cost | Answer-generation tokens at configured prices plus answer-path Cohere calls at the configured per-query charge; judge cost is separate. Retrieval-only modes currently report zero, and embedding/retrieval-rerank costs are not included. |

Metrics that do not apply are reported as `N/A`, not zero. Retrieval-only runs do
not invent answer outcomes, and unanswerable questions do not dilute retrieval
means with a fake zero recall.

## Recorded result: keyless BM25 baseline

Run date: **2026-12-27**  
Commit: `49db65d`  
Dataset: `v1` (`20c84217a418316853f1dbe8e3ef78c312820efca4fe95c99579af8b6b7f2f1a`)  
Mode: `bm25-only`, retrieval-only, three repeats, 478-page corpus

### Overall

| Metric | Mean over 3 repeats |
| --- | ---: |
| Recall@10 | 0.900000 |
| nDCG@10 | 0.791587 |
| p50 latency | 5.33 ms |
| p95 latency | 7 ms |
| Estimated serving cost | $0.00 |
| Degraded questions | 0 |

Recall@10 was identical across all three repeats; nDCG@10 differed only at
floating-point precision. The latency numbers are local measurements on this
machine, not a production SLO.

### By question category

| Category | Recall@10 | nDCG@10 |
| --- | ---: | ---: |
| DIRECT_FACTUAL (60) | 0.966667 | 0.849870 |
| MULTI_SECTION (20) | 0.800000 | 0.724437 |
| EXACT_IDENTIFIER (10) | 0.700000 | 0.576186 |
| UNANSWERABLE (10) | N/A | N/A |

### Failure analysis

Fourteen answerable questions had less than perfect recall. Five had zero
Recall@10:

- Configuration-tree property naming in Spring Boot.
- The Spring Boot property controlling graceful versus immediate shutdown.
- PostgreSQL's default transaction isolation level.
- The SQLSTATE code for `unique_violation`.
- The SQLSTATE code for `deadlock_detected`.

The exact-identifier category is the weakest (0.70 Recall@10). These questions
usually describe a property or error code without naming it, so lexical BM25
can rank explanatory passages that do not contain the requested identifier.
Multi-section questions score lower because all required chunks must be in the
top 10; retrieving one relevant section is not enough.

This is the baseline, not evidence that hybrid retrieval is better. The next
comparison should run BM25, dense, hybrid RRF, and hybrid RRF + Cohere on the
same questions and report both the aggregate and these failure categories.

## Reproduce or extend the results

- Add or replace questions in `evaluation/golden-seed-v1.jsonl` while keeping
  the full-mode distribution valid: exactly 100 questions, 90 answerable, and
  at least 50 direct / 20 multi-section / 10 exact-identifier plus 10
  unanswerable. Keep evidence anchors exact and scoped, then regenerate and
  validate both projections:

  ```bash
  ./scripts/run-evaluation.sh \
    --retrieval-only --retrievers bm25 --materialize-golden
  cp data/evaluation/output/golden-heading.jsonl \
     data/evaluation/output/golden-fixed.jsonl \
     data/evaluation/output/golden-manifest.json \
     evaluation/
  ./scripts/run-evaluation.sh --verify-golden
  ```

  Materialization writes to the output directory; the copy step updates the
  versioned projections that `--verify-golden` and subsequent runs use.
- Keep raw documents out of Git. Update `corpus-v1.json` and its checksums when
  the pinned corpus changes, then rebuild the indexes.
- Compare retrieval modes only with the same corpus, gold projections, depths,
  and repeat count. Record the git commit separately and keep the
  dataset/config/model/prompt hashes shown in the report.
- Before enabling a quality threshold, run the full evaluation three times and
  use the noise summary to choose a threshold wider than run-to-run variance.