# Hybrid RAG Engine

A Java 21 and Spring Boot service for hybrid retrieval-augmented generation over documents. The design combines Lucene BM25, Qdrant dense retrieval, reciprocal rank fusion, hosted reranking, and grounded answer generation.

## Architecture and learning guide

New to RAG, or want to understand why the pieces fit together? Start with
[ARCHITECTURE.md](ARCHITECTURE.md). It walks through ingestion, chunking,
sparse and dense retrieval, reciprocal rank fusion, cross-encoder-style
reranking, grounded generation, citation checks, failure behavior, and
evaluation, with flowcharts and small examples.

## Current foundation

- Spring Boot 3.4 modular-monolith skeleton
- Reactive WebFlux runtime on Netty
- Liveness and readiness endpoints
- Maven tests and GitHub Actions CI

## Run locally

For the complete upload → index → ask workflow, including configuration,
verification, troubleshooting, and cleanup, see [PLAYBOOK.md](PLAYBOOK.md).

Start PostgreSQL and Qdrant, then run the service:

```bash
docker compose up -d
mvn spring-boot:run
```

```bash
curl http://localhost:8080/health/live
curl http://localhost:8080/health/ready
```

Load the hosted-model keys, upload at least one document, and wait for its
version to become `READY` (all steps are in [PLAYBOOK.md](PLAYBOOK.md)). Then ask
a grounded question:

```bash
curl -X POST http://localhost:8080/v1/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"How does hybrid retrieval work?"}'
```

The response contains either a cited answer or a structured abstention, along with
citation metadata, retrieval/rerank scores, model IDs, degradation flags, and a trace ID.

## Test

Tests use Testcontainers, so Docker must be running:

```bash
mvn verify
```

## Evaluation

See [EVALUATION.md](EVALUATION.md) for the versioned corpus and golden set,
the retrieval/answer evaluation commands, metric definitions, and the recorded
keyless BM25 baseline.
