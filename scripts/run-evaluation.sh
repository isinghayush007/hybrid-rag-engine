#!/usr/bin/env bash
# Skeleton for the offline evaluation runner. The full runner arrives in a later increment.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: scripts/run-evaluation.sh [--retrieval-only|--full]

  --retrieval-only  Run retrieval metrics only (default mode is full).
  --full            Run retrieval and answer evaluation (may incur paid API calls).

Set RAG_EVALUATION_ENABLED=true and the provider credentials in the environment.
RAG_EVALUATION_CONFIRM_PAID_RUN=true is required by the runner before paid calls.
EOF
}

mode="full"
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
export RAG_EVALUATION_MODE="$mode"

exec mvn --batch-mode --no-transfer-progress spring-boot:run \
  -Dspring-boot.run.main-class=io.github.isinghayush007.hybridrag.evaluation.EvaluationApplication \
  -Dspring-boot.run.profiles=evaluation