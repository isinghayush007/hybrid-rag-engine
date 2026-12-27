# Run playbook: store a document, then query it

This playbook runs the complete local path:

**start dependencies → upload a document → wait for indexing → verify the stores → ask a question → inspect citations → clean up**

It is intentionally a task-oriented playbook. A runbook would additionally cover production incidents, alerts, backups, and recovery.

## 1. Check the current implementation boundary

The core document and query paths are implemented:

| Capability | Current state |
| --- | --- |
| Markdown, HTML, and native-text PDF parsing | Implemented |
| Heading-aware 400-token chunks with 60-token overlap | Implemented |
| Raw-document storage and PostgreSQL document/version registry | Implemented |
| OpenAI embeddings, Qdrant vectors, and Lucene BM25 indexing | Implemented |
| Asynchronous ingestion with `INDEXING`, `READY`, and `FAILED` version states | Implemented |
| Hybrid retrieval with RRF, Cohere reranking, and Claude grounded answers | Implemented |
| Citation validation, structured abstention, and trace IDs | Implemented |
| Document upload, list, get, and delete APIs | Implemented |
| Golden-set evaluation and comparison reports | Not implemented yet |
| Full Prometheus/Grafana observability and app-in-Compose packaging | Not implemented yet |
| BM25-only/dense-only degradation when query embedding or one retriever fails | Not implemented yet |

The 194 Maven tests pass on JDK 21. They cover parsing, chunking, registry
behavior, indexing logic, retrieval/fusion, citation validation, and HTTP
contracts. External model clients and Qdrant are tested with fakes/mocks; a real
hosted-provider run still needs your API keys.

Three operational limitations matter while running this playbook:

- `/health/ready` currently reports process health only. It does not verify PostgreSQL, Qdrant, or Lucene.
- A query-embedding, Qdrant, or Lucene failure can fail `/v1/ask`; only rerank failure currently has a degraded fallback.
- If the service restarts while ingestion is queued/running, that in-memory work is lost. Re-upload the same bytes and `sourceUri` to retry.

## 2. Install prerequisites

You need:

- JDK 21
- Maven 3.9+
- Docker with Compose
- `curl`
- `jq`

On macOS, select Java 21 explicitly if another JDK is the default:

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
java -version
mvn -version
```

On Linux, set `JAVA_HOME` to your JDK 21 installation before running Maven.

You also need hosted-model credentials:

| Variable | Used for | Required for this playbook |
| --- | --- | --- |
| `OPENAI_API_KEY` | Document and query embeddings | Yes |
| `COHERE_API_KEY` | Reranking | Yes for the full pipeline; failure falls back to RRF order |
| `ANTHROPIC_API_KEY` | Grounded answer generation | Yes |

Keep these keys in your shell or an untracked `.env` file. Never commit them.

## 3. Configure the service

From the repository root:

```bash
cp .env.example .env
```

Edit `.env` and fill in `OPENAI_API_KEY`, `COHERE_API_KEY`, and `ANTHROPIC_API_KEY`.

Load the file in the shell that will start Spring Boot:

```bash
set -a
source .env
set +a
```

The defaults connect to PostgreSQL on `localhost:5432`, Qdrant on
`localhost:6333`, and the application on port `8080`.

## 4. Start PostgreSQL and Qdrant

```bash
docker compose up -d --wait
docker compose ps
```

Wait until both dependencies respond:

```bash
docker compose exec postgres pg_isready -U hybrid_rag -d hybrid_rag
curl -fsS --retry 10 --retry-connrefused --retry-delay 1 \
  http://localhost:6333/collections | jq .
```

PostgreSQL stores the registry. Qdrant stores vectors and chunk payloads.
The raw uploaded bytes and Lucene index are stored locally under `data/`.

## 5. Start the application

In the same shell where Java 21 and the `.env` values are loaded:

```bash
mvn spring-boot:run
```

From a second terminal, check the process:

```bash
curl -fsS http://localhost:8080/health/live | jq .
curl -fsS http://localhost:8080/health/ready | jq .
```

Both currently return `{"status":"UP"}` when the application is running.

## 6. Create a sample document

Run the remaining shell commands in the second terminal. They use one temporary
working directory, so keep this terminal session open.

```bash
export BASE_URL=http://localhost:8080
export QDRANT_URL=http://localhost:6333
export WORK_DIR="$(mktemp -d)"

cat > "$WORK_DIR/orbit-handbook.md" <<'EOF'
# Orbit Handbook

## Password reset

Orbit password-reset links expire after 20 minutes.

## Session timeout

Orbit signs users out after 30 minutes of inactivity.
EOF

export DOCUMENT_PATH="$WORK_DIR/orbit-handbook.md"
export SOURCE_URI="test://orbit-handbook"
```

To use your own document instead, set `DOCUMENT_PATH` and `SOURCE_URI` to your
values. Supported inputs are Markdown, HTML, and native-text PDF. Give the file
a supported extension (`.md`, `.markdown`, `.html`, `.htm`, or `.pdf`); the
current parser selection uses the filename, not the multipart content type.

## 7. Store the document

Upload the file as multipart form data:

```bash
export HTTP_CODE="$(curl -sS \
  -o "$WORK_DIR/upload.json" \
  -w '%{http_code}' \
  -F "file=@${DOCUMENT_PATH};type=text/markdown" \
  -F "sourceUri=${SOURCE_URI}" \
  "$BASE_URL/v1/documents")"

printf 'HTTP %s\n' "$HTTP_CODE"
jq . "$WORK_DIR/upload.json"
```

A new upload returns **202 Accepted** with a body similar to:

```json
{
  "documentId": "...",
  "versionId": "...",
  "status": "INDEXING"
}
```

Do not continue unless the response contains both IDs. Then save them:

```bash
export DOCUMENT_ID="$(jq -r '.documentId' "$WORK_DIR/upload.json")"
export VERSION_ID="$(jq -r '.versionId' "$WORK_DIR/upload.json")"
printf 'documentId=%s\nversionId=%s\n' "$DOCUMENT_ID" "$VERSION_ID"
```

The same `sourceUri` identifies the same logical document. Uploading identical
bytes and index configuration returns the existing version with HTTP 200;
changed content creates a new version.

## 8. Wait for ingestion to finish

Ingestion is asynchronous: the service parses and chunks the document, calls
OpenAI for embeddings, writes Qdrant and Lucene, and only then activates the
version.

Poll the version until it becomes `READY`:

```bash
export STATUS=""

for attempt in {1..60}; do
  curl -fsS "$BASE_URL/v1/documents/$DOCUMENT_ID" > "$WORK_DIR/document.json"
  STATUS="$(jq -r --arg version "$VERSION_ID" \
    '.versions[] | select(.versionId == $version) | .status' \
    "$WORK_DIR/document.json")"

  printf 'Attempt %s: %s\n' "$attempt" "$STATUS"

  if [ "$STATUS" = "READY" ] || [ "$STATUS" = "FAILED" ]; then
    break
  fi
  sleep 2
done

jq '{documentId, sourceUri, status, activeVersionId, chunkCount, versions}' \
  "$WORK_DIR/document.json"
```

For a successful run, verify all of the following:

- The uploaded version has `status: "READY"`.
- `activeVersionId` equals `$VERSION_ID`.
- `chunkCount` is greater than zero.
- `readyAt` is populated.

If the version is `FAILED`, inspect the sanitized failure before retrying:

```bash
jq --arg version "$VERSION_ID" \
  '.versions[] | select(.versionId == $version) | {status, errorCode, errorMessage}' \
  "$WORK_DIR/document.json"
```

## 9. Verify the stored data

### PostgreSQL registry

The registry stores metadata, not chunk text or vectors:

```bash
docker compose exec -T postgres psql -U hybrid_rag -d hybrid_rag \
  -c "SELECT d.document_id, d.source_uri, d.active_version_id, v.status, v.chunk_count
      FROM documents d
      JOIN document_versions v ON v.version_id = d.active_version_id
      WHERE d.document_id = '${DOCUMENT_ID}';"
```

### Qdrant vectors

The collection is created automatically during ingestion. Check its vector
configuration and count only this version's points:

```bash
curl -fsS "$QDRANT_URL/collections/document_chunks_v1" \
  | jq '{status: .result.status, points: .result.points_count, vectors: .result.config.params.vectors}'

curl -fsS \
  -H 'Content-Type: application/json' \
  -d "{\"filter\":{\"must\":[{\"key\":\"document_id\",\"match\":{\"value\":\"$DOCUMENT_ID\"}},{\"key\":\"version_id\",\"match\":{\"value\":\"$VERSION_ID\"}}]},\"exact\":true}" \
  "$QDRANT_URL/collections/document_chunks_v1/points/count" \
  | jq .
```

The filtered point count should equal the version's `chunkCount`; filtering by
both IDs avoids counting chunks retained for older versions. The vector size
should be `1536` with cosine distance.

### Raw document and Lucene

```bash
find data/documents data/lucene -maxdepth 2 -type f | sort
```

`data/documents` contains content-addressed original bytes. `data/lucene`
contains the embedded BM25 index.

## 10. Query the document

Ask a question whose answer appears in the sample:

```bash
export ASK_CODE="$(curl -sS \
  -o "$WORK_DIR/answer.json" \
  -w '%{http_code}' \
  -H 'Content-Type: application/json' \
  -d '{"question":"How long are Orbit password-reset links valid?"}' \
  "$BASE_URL/v1/ask")"

printf 'HTTP %s\n' "$ASK_CODE"
jq . "$WORK_DIR/answer.json"
```

The question must be non-blank and at most 4,000 characters. HTTP 200 can mean
either `ANSWERED` or `ABSTAINED`, so inspect the body rather than relying on the
status code alone.

For a healthy provider setup, verify:

- HTTP status is 200.
- `status` is `ANSWERED`.
- `answer` states that the link expires after 20 minutes.
- `citations` is non-empty.
- Each citation has the uploaded `documentId`, a `chunkId`, `sourceUri`, and
  heading metadata.
- `degraded` is an empty array. `["rerank"]` means Cohere failed and the answer
  used RRF order instead.
- `traceId` is present.

You can assert the main response contract with:

```bash
jq -e --arg doc "$DOCUMENT_ID" \
  '.status == "ANSWERED"
   and (.answer | type == "string" and length > 0)
   and (.citations | length > 0)
   and all(.citations[]; .documentId == $doc)
   and (.traceId | length > 0)' \
  "$WORK_DIR/answer.json"
```

The command prints `true` when the checks pass.

## 11. Verify idempotent re-ingestion

Upload the same bytes with the same `sourceUri` again:

```bash
export DUPLICATE_CODE="$(curl -sS \
  -o "$WORK_DIR/duplicate.json" \
  -w '%{http_code}' \
  -F "file=@${DOCUMENT_PATH};type=text/markdown" \
  -F "sourceUri=${SOURCE_URI}" \
  "$BASE_URL/v1/documents")"

printf 'HTTP %s\n' "$DUPLICATE_CODE"
jq . "$WORK_DIR/duplicate.json"
```

Expect HTTP 200, the same `documentId` and `versionId`, and `status: "READY"`.
No new version or duplicate chunks should be created.

## 12. Delete the sample document (optional)

```bash
curl -sS -o /dev/null -w 'DELETE HTTP %{http_code}\n' \
  -X DELETE "$BASE_URL/v1/documents/$DOCUMENT_ID"

curl -sS -o "$WORK_DIR/deleted.json" -w 'GET HTTP %{http_code}\n' \
  "$BASE_URL/v1/documents/$DOCUMENT_ID"
jq . "$WORK_DIR/deleted.json"
```

Delete returns 204 and is idempotent. A later get returns 404. The registry
entry is removed and Qdrant/Lucene cleanup is attempted; raw bytes are removed
when no other version references them. Index cleanup is best-effort: the API can
return 204 even if an index cleanup fails, so check the application log if stale
search results remain.

## 13. Stop and reset

Stop Spring Boot with `Ctrl+C`, then stop the containers:

```bash
docker compose down
```

Container data remains in the `postgres-data` and `qdrant-data` volumes.
Uploaded bytes and Lucene files remain under `data/`. This lets the next run
reuse the same documents and indexes.

To delete only the containers and their volumes:

```bash
docker compose down -v
```

That command is destructive: it removes the PostgreSQL registry and Qdrant
vectors. It does not remove `data/documents` or `data/lucene`.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| Maven reports an invalid Java release | Select JDK 21 with `JAVA_HOME`; the project targets Java 21. |
| `UNSUPPORTED_DOCUMENT_TYPE` | Use Markdown, HTML, or a PDF with extractable text. Image-only PDF OCR is not implemented. |
| `DOCUMENT_TOO_LARGE` | The default upload limit is 25 MiB. |
| `INGESTION_CAPACITY_EXCEEDED` | The bounded ingestion queue is full. Wait for active work to finish and retry. |
| Version becomes `FAILED` | Read `errorCode`/`errorMessage` from `GET /v1/documents/{id}` and check the application log. Common causes are a missing/invalid OpenAI key or Qdrant being unavailable. |
| Version stays `INDEXING` after an app restart | Ingestion work is in-memory and is not recovered at startup. Re-upload the same bytes and `sourceUri` to retry. |
| `status` is `ABSTAINED` | Check `abstentionReason`, confirm the version is `READY`, and ask a question answered explicitly by the document. `INSUFFICIENT_EVIDENCE` and `INVALID_CITATIONS` are structured outcomes, not HTTP failures. |
| `degraded` contains `rerank` | Cohere timed out, rejected the request, or returned an invalid response. Retrieval still uses the RRF fallback. |
| `/v1/ask` returns 500 | Query embedding, Lucene, or Qdrant failed. There is currently no BM25-only/dense-only fallback; check the OpenAI key and both retrieval stores. |
| `/v1/ask` returns 502 or 504 | Check the Anthropic key/provider status. 502 is a provider failure; 504 is a generation timeout. |
| Qdrant connection errors | Run `docker compose ps` and `curl http://localhost:6333/collections`; confirm port 6333 is not occupied by another process. |
| Port 5432, 6333, or 8080 is already allocated | Stop the conflicting process or override the port through Compose/`SERVER_PORT`. |

This service is a single-tenant local demo without end-user authentication.
Bind it to localhost and do not expose it directly to a shared network.