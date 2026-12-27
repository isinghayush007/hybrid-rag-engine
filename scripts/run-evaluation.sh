#!/usr/bin/env bash
# Run the offline evaluation pipeline against the pinned corpus.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: scripts/run-evaluation.sh [options]

Modes:
  --retrieval-only          Retrieval metrics only (no answer/judge calls).
  --full                    Retrieval and answer evaluation (requires --confirm-paid).

Options:
  --repeat N                Run N repeats against the prepared indexes (default 1).
  --rebuild-index           Rebuild the corpus and fixed-baseline indexes.
  --materialize-golden      Materialize heading/fixed gold projections into the output dir.
  --verify-golden           Validate the configured gold projections and exit.
  --retrievers LIST         Comma-separated: bm25,dense,hybrid,hybrid-rerank,fixed-hybrid.
  --confirm-paid            Allow hosted answer/judge calls (sets confirm-paid-run=true).
  -h, --help                Show this help.

A BM25-only retrieval run needs no API keys. Dense, hybrid, rerank, and full runs require the
relevant provider keys (OPENAI_API_KEY, COHERE_API_KEY, ANTHROPIC_API_KEY). Full runs also require
token prices under rag.evaluation.model-prices and --confirm-paid.

Reports are written to RAG_EVALUATION_OUTPUT_PATH (default ./data/evaluation/output).
EOF
}

mode=""
repeat=""
retrievers=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --retrieval-only)
      mode="retrieval-only"
      shift
      ;;
    --full)
      mode="full"
      shift
      ;;
    --repeat)
      repeat="${2:-}"
      if [[ ! "$repeat" =~ ^[1-9][0-9]*$ ]]; then
        echo "--repeat requires a positive integer" >&2
        exit 2
      fi
      shift 2
      ;;
    --rebuild-index)
      export RAG_EVALUATION_REBUILD=true
      shift
      ;;
    --materialize-golden)
      export RAG_EVALUATION_MATERIALIZE_GOLDEN=true
      shift
      ;;
    --verify-golden)
      export RAG_EVALUATION_VERIFY_GOLDEN_ONLY=true
      shift
      ;;
    --retrievers)
      retrievers="${2:-}"
      if [[ -z "$retrievers" ]]; then
        echo "--retrievers requires a comma-separated list" >&2
        exit 2
      fi
      shift 2
      ;;
    --confirm-paid)
      export RAG_EVALUATION_CONFIRM_PAID_RUN=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

cd "$(dirname "$0")/.."

export RAG_EVALUATION_ENABLED="${RAG_EVALUATION_ENABLED:-true}"
if [[ "$mode" == "retrieval-only" ]]; then
  export RAG_EVALUATION_ANSWER_PATH_ENABLED=false
elif [[ "$mode" == "full" ]]; then
  export RAG_EVALUATION_ANSWER_PATH_ENABLED=true
fi
if [[ -n "$repeat" ]]; then
  export RAG_EVALUATION_REPEAT_COUNT="$repeat"
fi
if [[ -n "$retrievers" ]]; then
  export RAG_EVALUATION_RETRIEVERS="$retrievers"
fi

exec mvn --batch-mode --no-transfer-progress spring-boot:run \
  -Dspring-boot.run.main-class=io.github.isinghayush007.hybridrag.evaluation.EvaluationApplication \
  -Dspring-boot.run.profiles=evaluation