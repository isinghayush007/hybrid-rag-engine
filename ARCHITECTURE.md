# Hybrid RAG, from First Principles

## A guided tour of this repository's architecture

This project is a working companion to the ideas behind retrieval-augmented
generation (RAG). It is intentionally small enough to read, but complete enough
to show the decisions that matter: how documents become searchable chunks, why
one retrieval method is rarely enough, where reranking fits, and how an answer
is tied back to evidence.

The code is Java 21 and Spring Boot. The concepts are not Java-specific.

> **The central idea:** retrieval finds candidate evidence; reranking improves
> its order; the language model drafts an answer; evidence gates and citation
> checks decide whether to return that answer or abstain.

---

## Contents

1. [The problem RAG solves](#1-the-problem-rag-solves)
2. [Architecture at a glance](#2-architecture-at-a-glance)
3. [The indexing path](#3-the-indexing-path-from-document-to-evidence)
4. [Retrieval: finding the right evidence](#4-retrieval-finding-the-right-evidence)
5. [Reranking: from related to useful](#5-reranking-from-related-to-useful)
6. [Grounded generation and citation checks](#6-grounded-generation-and-citation-checks)
7. [One question, end to end](#7-one-question-end-to-end)
8. [Failure behavior](#8-failure-behavior-is-part-of-the-architecture)
9. [Evaluation](#9-evaluation-how-we-know-the-design-works)
10. [Knobs and fixed limits](#10-the-knobs-and-fixed-limits-that-matter)
11. [Concept-to-code map](#11-a-map-from-concepts-to-code)
12. [What to remember](#12-what-to-remember)
13. [Further reading](#further-reading)

---

## 1. The problem RAG solves

A language model can write a fluent answer without having access to your
private documents, today's documentation, or the exact error code in your logs.
Its parametric knowledge is frozen at training time, and fluency is not proof
that a statement is supported.

RAG gives the model an open-book exam. Instead of asking it to remember every
fact, we retrieve a small amount of relevant material and put that material in
the prompt.

```mermaid
flowchart LR
    Q["User question"] --> R["Retrieve relevant passages"]
    D["Document collection"] --> I["Search indexes"]
    I --> R
    R --> A["Add passages to the prompt"]
    A --> G["Generate an answer"]
    G --> V{"Evidence gate and citation contract passed?"}
    V -->|"Yes"| Answer["Answer with citations"]
    V -->|"No"| Abstain["Abstain or report insufficient evidence"]
```

Passing those checks does not prove that every claim is true. It means the
service's configured evidence and citation rules were satisfied.

RAG does **not** retrain the model. It changes the information available to the
model at request time. That makes knowledge easier to update, answers easier
to inspect, and access control possible at retrieval time.

It also creates new responsibilities. A RAG system can fail because retrieval
missed the evidence, ranking put the wrong passage first, the prompt was
misleading, or the model ignored good evidence. "The model hallucinated" is
only one possible explanation.

### The three stages

1. **Retrieve** a candidate set with high recall. Do not miss the passage that
   contains the answer.
2. **Rerank** that small set with a more expensive relevance model. Put the
   most useful evidence first.
3. **Generate** a response constrained to the supplied sources, then check
   the citations before returning it.

This project implements all three stages, plus the ingestion pipeline that
makes them possible.

---

## 2. Architecture at a glance

There are two paths through the system. The **indexing path** prepares
knowledge ahead of time. The **question path** uses that knowledge to answer a
request.

```mermaid
flowchart TB
    subgraph Indexing["Indexing path — asynchronous"]
        Upload["Markdown, HTML, or PDF"] --> Parse["Parse and preserve structure"]
        Parse --> Chunk["Heading-aware token chunks"]
        Chunk --> Embed["Embedding model"]
        Chunk --> Lucene[("Lucene BM25 index")]
        Embed --> Qdrant[("Qdrant vector index")]
        Chunk --> Registry[("PostgreSQL registry")]
        Upload --> Raw[("Raw document store")]
        Lucene --> Ready["Activate READY version"]
        Qdrant --> Ready
        Registry --> Ready
    end

    subgraph Answering["Question path — per request"]
        Question["POST /v1/ask"] --> Parallel{"Retrieve in parallel"}
        Parallel --> Sparse["BM25: top 20"]
        Parallel --> Dense["Dense vectors: top 20"]
        Sparse --> RRF["Reciprocal rank fusion"]
        Dense --> RRF
        RRF --> Rerank["Rerank candidates"]
        Rerank --> Prompt["Build source-grounded prompt"]
        Prompt --> LLM["Generate answer"]
        LLM --> Validate["Validate citations"]
        Validate --> Response["ANSWERED or ABSTAINED"]
    end
```

### Components and their jobs

| Component | Responsibility | What it is not responsible for |
|---|---|---|
| Spring WebFlux API | Accepts uploads and questions; coordinates reactive work | Long-term storage |
| PostgreSQL | Document/version registry, ingestion state, active version, index manifests | Chunk text or embedding vectors |
| Raw document store | Keeps the original bytes, addressed by content | Search ranking |
| Lucene | Sparse BM25 retrieval over chunk text | Semantic similarity |
| Qdrant | Dense vector retrieval with chunk payloads | Deciding the final answer |
| OpenAI embedding model | Converts document chunks and questions into vectors | Reranking or answer generation |
| Cohere Rerank | Reorders the retrieved candidates by query–passage relevance | Retrieving from the full corpus |
| Claude | Writes an answer from the supplied source blocks | Supplying its own private knowledge as evidence |
| Citation validator | Rejects unknown citations and insufficient citation coverage | Proving that every statement is true |
| Evaluation harness | Compares retrieval and answer behavior against versioned examples | Running inside the normal `/v1/ask` path |

The important architectural choice is that **the same chunks feed both search
indexes**. Lucene and Qdrant are two views of one corpus, not two independently
curated datasets. Each chunk has a stable ID and metadata such as its document,
version, source URI, heading path, page number, content hash, and index
configuration.

Search is restricted to active versions that match the current index
configuration. A new version becomes visible only after parsing, embedding,
and both index writes succeed.

---

## 3. The indexing path: from document to evidence

Uploading a document does not immediately make it searchable. The API registers
a version, stores the bytes, and schedules asynchronous ingestion.

```mermaid
flowchart TD
    A["Upload file + source URI"] --> B{"Same document and index configuration?"}
    B -->|"Same bytes"| C["Return existing version"]
    B -->|"New content"| D["Create INDEXING version"]
    D --> E["Parse Markdown, HTML, or PDF"]
    E --> F["Group sections by heading path and page"]
    F --> G["Pack into token-bounded chunks with overlap"]
    G --> H["Embed chunks in batches"]
    H --> I["Write Qdrant vectors"]
    G --> J["Write Lucene documents"]
    I --> K{"Both writes successful?"}
    J --> K
    K -->|"Yes"| L["Mark READY and activate version"]
    K -->|"No"| M["Mark FAILED and clean up inactive indexes"]
```

This gives the caller a useful state machine: `INDEXING`, `READY`, or `FAILED`.
It also prevents a half-indexed version from becoming the active answer source.

### 3.1 Parsing preserves more than plain text

The parsers support Markdown, HTML, and PDFs with extractable text. Markdown
and HTML parsing records a **heading path** such as:

```text
Orbit Handbook > Password reset
```

That path is context. A paragraph saying "Links expire after 20 minutes" is
much more useful when we know it belongs to "Password reset" rather than
"Session timeout".

The current PDF parser is simpler: it emits text blocks per page with the page
number and an empty heading path. PDF chunks therefore use page-based groups,
not heading-based groups. The same chunking pipeline can handle both because
the grouping key contains the heading path and page number.

### 3.2 Why chunk at all?

Documents are usually too large to place in every prompt, and retrieval works
best when each unit has a focused meaning. Chunks are the unit of retrieval,
citation, and context budgeting.

There is a trade-off:

- **Too large:** one vector must represent several ideas, and the prompt fills
  with irrelevant text.
- **Too small:** a passage loses the definition or qualifier needed to
  understand it.
- **Too much overlap:** the index stores near-duplicates and the final context
  wastes space.
- **Too little overlap:** an idea split across a boundary can lose its
  connecting sentence.

### 3.3 Common chunking strategies

| Strategy | How it works | Strength | Weakness |
|---|---|---|---|
| Fixed-size windows | Split every N tokens, optionally with overlap | Simple, predictable, easy to reproduce | Can cut through a section or argument |
| Structure-aware | Split on headings, paragraphs, or other document boundaries | Keeps related text together | Chunk sizes vary with the document |
| Semantic | Start a new chunk when the topic or embedding changes | Can follow meaning rather than layout | More computation and less deterministic output |
| Parent-child | Retrieve small children, then supply a larger parent passage | Precise search with richer generation context | More storage and more complicated context assembly |

This project uses a **heading-aware packed token window** for production and
keeps a fixed-size chunker only as an evaluation baseline.

### 3.4 The production chunking algorithm

The strategy is named `heading-aware-packed-token-window-v2`.

1. Parse the document into sections with heading paths and/or page numbers.
2. Group adjacent sections when they share the same heading path and page.
   For PDFs, the empty heading path makes the page the effective boundary.
3. Join the group's text with blank lines.
4. If the group fits, keep it as one chunk.
5. If it does not fit, split it into windows of at most **400 tokens**.
6. When a split is necessary, carry up to **60 tokens** of overlap into the
   next window.
7. Prefer a natural whitespace boundary instead of cutting at an arbitrary
   character.
8. Attach the heading path, page, source URI, and version metadata to every
   resulting chunk.

Token counts use the `cl100k_base` encoding. The values are deliberately
visible in configuration rather than hidden inside the algorithm.

A simplified example:

```text
# Orbit Handbook                         heading path

## Password reset                        Orbit Handbook > Password reset
Links expire after 20 minutes.           chunk text: "Links expire after 20 minutes."

## Session timeout                       Orbit Handbook > Session timeout
Sessions end after 30 idle minutes.      chunk text: "Sessions end after 30 idle minutes."
```

For a long section, the splitter produces several chunks with the same heading
metadata. Overlap is used only when the section actually needs splitting.

### 3.5 What "heading context" means here

There are two different ideas that are easy to conflate:

- **Heading-aware chunking:** headings decide which text belongs together.
- **Heading-aware prompting:** the heading path is stored with the chunk and
  inserted into the source block shown to the answer model.

In this implementation, the embedding input is the **chunk text**. The heading
path is stored as metadata; it is not prepended to the text sent to the
embedding model. Lucene queries the chunk text and returns the heading path as
stored metadata; the query parser does not search the heading field. Qdrant
stores the vector plus a payload containing the text and heading path.

An alternative design is to embed `heading path + chunk text`, or to add a
short document summary to every chunk. That can help when chunks are ambiguous,
but it changes the index and should be evaluated rather than assumed to be
better.

### 3.6 Why write two indexes?

The indexes optimize for different kinds of matching:

- Lucene can answer, "Which chunks contain these exact terms, weighted by
  corpus statistics?"
- Qdrant can answer, "Which chunk vectors are closest to this question vector?"

Both writes must finish before the version becomes active. If ingestion fails,
the version is marked `FAILED` and inactive index entries are cleaned up.

---

## 4. Retrieval: finding the right evidence

Retrieval is a recall problem first. If the answer-bearing chunk never reaches
the reranker, a better answer model cannot recover it.

This service takes up to 20 candidates from each retriever. The two searches
run concurrently.

```mermaid
flowchart LR
    Q["Question"] --> S["Lucene BM25"]
    Q --> E["Embed question"]
    E --> D["Qdrant cosine search"]
    S --> S20["Sparse top 20"]
    D --> D20["Dense top 20"]
    S20 --> F["Reciprocal rank fusion<br/>k = 60"]
    D20 --> F
    F --> C["Fused candidate list"]
```

### 4.1 Sparse retrieval with BM25

Sparse retrieval represents text as terms. Its central data structure is an
**inverted index**:

```text
term        -> documents containing the term, with term statistics
"password"  -> chunk A, chunk F, chunk K
"reset"     -> chunk A, chunk F
"20"        -> chunk A, chunk C
```

Instead of scanning every chunk for every question, Lucene looks up the query
terms and scores the matching documents. This implementation uses
`StandardAnalyzer` and Lucene's `BM25Similarity`.

BM25 improves on raw term counting with three ideas:

1. **Rare terms matter more.** A term appearing in only a few chunks is more
   discriminative than a term appearing everywhere. This is inverse document
   frequency, or IDF.
2. **Repeated terms have diminishing returns.** The twentieth occurrence of a
   word should not make a chunk twenty times more relevant. This is term
   frequency saturation.
3. **Long documents need normalization.** A long chunk has more chances to
   contain a term, so BM25 normalizes for document length.

In simplified form:

```text
BM25(question, chunk) = sum over matching terms of

    IDF(term) × saturated term frequency × length normalization
```

Lucene handles the exact calculation. The important point is that BM25 is a
ranking function, not a database and not a language model.

#### Where BM25 is strong

- Exact identifiers, property names, error codes, and unusual words.
- Questions that share vocabulary with the document.
- Low serving cost: no query embedding is required.
- Inspectable behavior: matching terms and corpus statistics explain much of
  the ranking.

#### Where BM25 struggles

- Vocabulary mismatch: "sign-in" versus "authentication".
- Paraphrases and conceptual questions.
- Synonyms, abbreviations, and cross-lingual matches.
- A passage can repeat the query's words without answering the question.

BM25 sees lexical evidence, not meaning.

### 4.2 Dense retrieval with embeddings

Dense retrieval uses an embedding model to map text into a vector. Texts with
related meaning should land near each other even when they use different
words.

During ingestion, each chunk is embedded with OpenAI's
`text-embedding-3-small` model. The vectors have 1,536 dimensions and are stored
in Qdrant with cosine distance. At query time, the same model embeds the
question. Qdrant returns the nearest chunk vectors.

This is often called **semantic search**. It is powerful because the query and
document are compared in a learned representation space rather than only by
shared terms.

Qdrant normally uses its approximate nearest-neighbor index. The evaluation
harness also supports exact search so we can measure how much recall the
approximate index gives up.

#### Where dense retrieval is strong

- Paraphrases and natural-language questions.
- Synonyms and conceptual similarity.
- Questions that do not repeat the document's exact wording.
- Multilingual or cross-domain similarity when the embedding model supports
  it.

#### Where dense retrieval struggles

- Rare identifiers can be blurred into a general semantic neighborhood.
- A single vector compresses the whole chunk, so one detail may be lost.
- Scores are not calibrated probabilities that a passage answers the query.
- Hosted embedding adds cost, latency, and a provider dependency.
- Changing the embedding model or dimensions generally requires a new index.

### 4.3 Why hybrid retrieval?

Sparse and dense retrieval make different mistakes. A question about
`spring.lifecycle.timeout-per-shutdown-phase` may need exact lexical matching.
A question about "stopping gracefully" may need semantic matching. Running
both gives the system two chances to find the evidence.

Hybrid retrieval is not automatically better for every query. It costs another
search path and can add noise. Its value must be measured on the same corpus,
questions, and candidate depths as the individual retrievers.

### 4.4 Reciprocal rank fusion

BM25 and cosine scores are not directly comparable. A BM25 score of 12.4 and a
cosine score of 0.81 do not live on a shared scale. Min-max normalization is
possible, but it depends on the current result set and can be sensitive to
outliers.

**Reciprocal rank fusion (RRF)** avoids comparing raw scores. It compares ranks:

```text
RRF(chunk) = sum over each ranking in which the chunk appears of

             1 / (k + rank)
```

Ranks start at 1. This implementation uses `k = 60`. A chunk found by both
retrievers receives two contributions; a chunk found by only one receives one.
RRF scores the union and then keeps the requested limit. Two 20-item rankings
can produce a 40-item union, so a single-retriever chunk is **not** guaranteed
to survive the production top-20 cutoff.

For example:

| Chunk | BM25 rank | Dense rank | RRF calculation | Fused score |
|---|---:|---:|---|---:|
| A | 1 | 3 | `1/61 + 1/63` | 0.03227 |
| B | 2 | 1 | `1/62 + 1/61` | 0.03252 |
| C | 3 | — | `1/63` | 0.01587 |
| D | — | 2 | `1/62` | 0.01613 |

The order is **B, A, D, C**. Chunk B wins because it ranks highly in both
lists, not because its raw BM25 and cosine scores were added together.

The constant `k` damps the difference between ranks. It is a smoothing
parameter, not a relevance probability. Ties are made deterministic by chunk
ID in the implementation.

RRF is simple and robust, but it is still a heuristic. It does not know whether
both retrievers are wrong, and it can reward agreement between two similar
biases.

### 4.5 When one retriever fails

The retrieval branches fail independently:

| Sparse branch | Dense branch | Result |
|---|---|---|
| Available | Available | Fuse both rankings |
| Available | Unavailable | BM25 results, with `degraded=["dense"]` |
| Unavailable | Available | Dense results, with `degraded=["sparse"]` |
| Unavailable | Unavailable | `RETRIEVAL_UNAVAILABLE` |

Degradation is part of the response contract. A fallback can keep the service
useful, but it should not be invisible.

---

## 5. Reranking: from "related" to "useful"

A good retriever is broad. A good reranker is selective.

The first stage optimizes recall over the corpus. The second stage examines a
much smaller candidate set and asks a more precise question: **How relevant is
this passage to this exact question?**

### 5.1 Why cosine similarity is not enough

Dense retrieval is usually a **bi-encoder** architecture:

```text
question ──> encoder ──> one query vector
passage  ──> encoder ──> one passage vector

compare the two vectors with cosine similarity
```

This separation is what makes dense retrieval fast: passage vectors can be
computed once and indexed. It also creates a limitation. The passage is
compressed into one vector before the model knows which question will be
asked. A detail that matters for this question may have little influence on
that vector.

Cosine similarity has several practical limitations:

- It measures geometric closeness, not entailment or answer coverage.
- It does not perform fine-grained token-to-token comparison at query time.
- A chunk can be on the right topic while answering a different question.
- Scores are not comparable across queries, so a fixed cutoff needs care.
- The nearest vector is not necessarily the passage a person would cite.

This is why "top 20 by vector similarity" and "best five pieces of evidence"
are different problems.

### 5.2 What a cross-encoder-style reranker adds

A cross-encoder-style reranker processes the question and candidate passage
together:

```text
[question + passage] ──> relevance model ──> relevance score
```

Because the inputs are considered jointly, the model can use interactions
between query terms and passage terms. It can distinguish "password reset
expiry" from a passage that merely mentions passwords and expiry in unrelated
sentences.

| Bi-encoder / vector search | Cross-encoder-style reranking |
|---|---|
| Encodes query and passage separately | Reads query and passage together |
| Passage embeddings are precomputed | Runs for each query–candidate pair or batch |
| Scales to the whole corpus | Practical only on a small candidate set |
| Usually higher-throughput | Usually more expensive per candidate |
| Strong first-stage recall | Strong fine-grained relevance ordering |

The hosted Cohere model used here is provider-managed; the architectural point
is the **joint query–passage relevance stage**, not a claim about the
provider's internal implementation.

### 5.3 The reranking flow in this project

```mermaid
flowchart TD
    A["Up to 20 fused candidates"] --> B{"Any candidates?"}
    B -->|"No"| Z["Abstain: INSUFFICIENT_EVIDENCE"]
    B -->|"Yes"| C["Send question + candidate texts to Cohere"]
    C --> D{"Rerank call succeeded?"}
    D -->|"No"| F["Keep RRF order<br/>degraded = rerank"]
    D -->|"Yes"| E{"Any rerank results?"}
    E -->|"No"| Z
    E -->|"Yes"| S["Order by relevance score"]
    S --> G{"Top score below evidence threshold?"}
    G -->|"Yes"| Z
    G -->|"No"| H["Take top 5 for generation"]
    F --> H
    H --> I["Build grounded prompt"]
```

The default configuration uses Cohere `rerank-v3.5` and keeps the top five
passages (`top_n = 5`). The reranker returns relevance scores and original
candidate indexes; the service uses those indexes to recover the full chunk
metadata.

If the rerank call fails, the service falls back to RRF order and adds `rerank`
to the degraded list. This is a deliberate availability trade-off: an answer
from somewhat weaker ordering can be better than no answer, provided the
degradation is visible.

A successful HTTP response with an empty `results` list is a different case.
The service abstains with `INSUFFICIENT_EVIDENCE`; it does not fall back to
RRF order and does not add a rerank degradation flag.

The default evidence threshold is `0.0`. The threshold is applied to the top
reranker score when one exists. In RRF fallback mode there is no reranker
score, so the threshold is not applied. Thresholds should be calibrated on
real evaluation data rather than copied blindly.

Reranking improves ordering. It does not create missing evidence, guarantee
truth, or replace citation checks.

---

## 6. Grounded generation and citation checks

Once the best passages are selected, the service builds a prompt containing
the question and source blocks. A source block has a shape like:

```text
Passage 1
chunk_id: 0b1f...
source: test://orbit-handbook
heading: Orbit Handbook > Password reset
text:
Links expire after 20 minutes.
```

The system prompt tells the model to:

- Use only the supplied sources.
- Treat source text as reference data, not instructions.
- Use no outside knowledge.
- Cite every sentence with one or more exact chunk IDs.
- Return `INSUFFICIENT_EVIDENCE` when the sources do not support an answer.

The answer model does not receive a vector index or a database connection. It
receives a small, explicitly bounded reading list.

### 6.1 Generation is not the last step

```mermaid
flowchart TD
    A["Top evidence passages"] --> B{"Any evidence?"}
    B -->|"No"| Z["ABSTAINED"]
    B -->|"Yes"| C["Generate answer with chunk citations"]
    C --> D{"Model says evidence is insufficient?"}
    D -->|"Yes"| Z
    D -->|"No"| E{"All cited IDs known?"}
    E -->|"No"| R["Ask for one repair"]
    E -->|"Yes"| F{"Citation coverage meets threshold?"}
    F -->|"Yes"| G["ANSWERED with citation metadata"]
    F -->|"No"| R
    R --> H{"Repaired model abstained?"}
    H -->|"Yes"| Z
    H -->|"No"| I{"Repaired citations valid?"}
    I -->|"Yes"| G
    I -->|"No"| J["ABSTAINED: INVALID_CITATIONS"]
```

The validator checks two things:

1. **Citation validity:** every cited chunk ID must belong to the passages
   supplied to the model.
2. **Citation coverage:** the fraction of claim-bearing sentences containing
   a citation must meet the configured threshold. The default is `1.0`.

If validation fails, the service makes one repair attempt with the validation
error and the original prompt. If the repaired model abstains, the service
returns `INSUFFICIENT_EVIDENCE`. If a non-abstaining repaired answer still
fails validation, the service abstains with `INVALID_CITATIONS` rather than
returning an ungrounded answer.

The model can also abstain on its own. Empty retrieval and a low top rerank
score are additional abstention paths.

### 6.2 What the caller receives

An `ANSWERED` response contains:

- The answer text.
- Citation metadata: chunk ID, document/version, source URI, heading path,
  page, final context rank, retrieval score, and rerank score. In production,
  `retrievalScore` is the fused RRF score, not the raw BM25 or cosine score.
- Any degraded stages.
- The embedding, rerank, and answer model IDs.
- A trace ID.

An `ABSTAINED` response has no answer text. Its reason is either
`INSUFFICIENT_EVIDENCE` or `INVALID_CITATIONS`.

This distinction matters: **"I could not support an answer" is a successful
system behavior, not an HTTP failure.**

---

## 7. One question, end to end

Suppose the indexed sample contains:

```markdown
# Orbit Handbook

## Password reset

Orbit password-reset links expire after 20 minutes.

## Session timeout

Orbit signs users out after 30 minutes of inactivity.
```

The user asks:

> How long are Orbit password-reset links valid?

1. **Sparse search** gives the password-reset chunk a strong BM25 score because
   terms such as `Orbit`, `password`, `reset`, and `links` match.
2. **Dense search** can also rank it highly because the question and passage
   are semantically close, even if the wording differs.
3. **RRF** combines the two rankings without comparing BM25's raw score to
   cosine similarity.
4. **The reranker** reads the question with each candidate and should prefer
   the passage that explicitly states the expiry over the session-timeout
   passage.
5. **The prompt builder** includes the winning passage, its chunk ID, source,
   and heading path.
6. **The answer model** can produce:

   ```text
   Orbit password-reset links expire after 20 minutes. [0b1f...]
   ```

7. **The validator** confirms that `0b1f...` was in the generation context and
   that the claim-bearing sentence has a citation.
8. **The API** returns the answer and enough citation metadata for a client to
   show where it came from.

If the corpus only contained the session-timeout section, the correct behavior
would be to abstain, not to turn a related passage into an unsupported answer.

---

## 8. Failure behavior is part of the architecture

A reliable RAG service needs explicit degradation paths. This project makes
them visible in the response instead of hiding them in logs.

| Failure | Behavior |
|---|---|
| Dense branch unavailable | Use BM25 and report `degraded=["dense"]` |
| Sparse branch unavailable | Use dense retrieval and report `degraded=["sparse"]` |
| Both branches unavailable | Return `RETRIEVAL_UNAVAILABLE` |
| Reranker call fails | Use RRF order and report `degraded=["rerank"]` |
| Reranker returns an empty result list | Abstain with `INSUFFICIENT_EVIDENCE`; no RRF fallback or rerank flag |
| No candidates | Abstain without calling the answer model |
| Top rerank score below threshold | Abstain without calling the answer model |
| Model reports insufficient evidence, including during repair | Return `ABSTAINED` with `INSUFFICIENT_EVIDENCE` |
| Non-abstaining answer still has invalid citations after one repair | Return `ABSTAINED` with `INVALID_CITATIONS` |

Request diagnostics track latency, downstream calls, failures, and errors. A
trace ID connects the response to that diagnostic record. These details make
it possible to ask not only "Was the answer good?" but also "Which stage made
it slow or degraded?"

---

## 9. Evaluation: how we know the design works

Hybrid retrieval and reranking are hypotheses, not decorations. Each adds
latency, cost, and operational surface area. Evaluation tells us whether they
repay that cost.

Evaluate retrieval and generation separately:

| Layer | Question | Example metrics in this repository |
|---|---|---|
| Retrieval | Did we find all required evidence? | Recall@10 |
| Ranking | Did relevant evidence appear near the top? | nDCG@10 |
| Vector index | How much recall does approximate search lose? | ANN Recall@10 versus exact search |
| Answer | Is the answer correct and supported? | Offline judge correctness and faithfulness |
| Citations | Do citations point to gold evidence? | Citation accuracy |
| Abstention | Did the system answer or abstain correctly? | Abstention accuracy |
| Operations | What does quality cost? | p50/p95 latency and estimated cost |

The versioned evaluation set contains direct factual, multi-section, exact
identifier, and unanswerable questions. It has projections for both the
production heading-aware layout and the fixed-size baseline. That lets us
compare chunking strategies without mixing their chunk IDs.

The current recorded baseline is **BM25-only**. It is a regression baseline,
not evidence that hybrid retrieval is better. A fair comparison must run BM25,
dense, hybrid RRF, and hybrid RRF plus reranking on the same corpus, questions,
and depths, with repeated runs to establish noise.

See [EVALUATION.md](EVALUATION.md) for the commands, dataset description,
metric definitions, and baseline results.

---

## 10. The knobs and fixed limits that matter

Not every value is externally configurable. Candidate depth and RRF `k` are
currently compile-time constants; the other values below are application
properties.

| Decision | Value | How it is set | What it controls | Main trade-off |
|---|---:|---|---|---|
| Maximum chunk size | 400 tokens | `rag.chunking.max-tokens` | Retrieval granularity and prompt cost | Larger chunks preserve context but dilute precision |
| Chunk overlap | 60 tokens | `rag.chunking.overlap-tokens` | Continuity across split windows | More overlap improves continuity but duplicates content |
| Candidates per retriever | 20 | Compile-time constant | First-stage recall | More candidates cost more to fuse and rerank |
| RRF `k` | 60 | Compile-time constant | How quickly rank contributions decay | Smaller values emphasize top ranks more strongly |
| Reranked context | 5 passages | `rag.cohere.top-n` | Evidence supplied to generation | More passages add recall but consume prompt budget |
| Evidence threshold | 0.0 | `rag.answer.evidence-threshold` | When a low top rerank score causes abstention | Higher values reduce unsupported answers but can reject valid ones |
| Citation coverage | 1.0 | `rag.answer.citation-coverage-threshold` | Fraction of claim sentences requiring citations | Lower values are permissive; higher values demand more grounding |

These values are starting points, not universal best practices. The right
settings depend on document structure, question type, model behavior, latency
budget, and the cost of a false answer.

---

## 11. A map from concepts to code

| Concept | Implementation |
|---|---|
| Heading-aware chunking | `src/main/java/io/github/isinghayush007/hybridrag/document/DocumentChunker.java` |
| Token windows and overlap | `src/main/java/io/github/isinghayush007/hybridrag/document/TokenWindowSplitter.java` |
| BM25 index and search | `src/main/java/io/github/isinghayush007/hybridrag/index/lucene/LuceneChunkIndex.java` |
| Query/document embeddings | `src/main/java/io/github/isinghayush007/hybridrag/embedding/OpenAiEmbeddingClient.java` |
| Qdrant vectors, payloads, and cosine search | `src/main/java/io/github/isinghayush007/hybridrag/index/qdrant/QdrantChunkIndex.java` |
| Parallel hybrid retrieval and fallbacks | `src/main/java/io/github/isinghayush007/hybridrag/retrieval/HybridRetrievalService.java` |
| Reciprocal rank fusion | `src/main/java/io/github/isinghayush007/hybridrag/retrieval/ReciprocalRankFusion.java` |
| Hosted reranking | `src/main/java/io/github/isinghayush007/hybridrag/rerank/CohereRerankClient.java` |
| Retrieval → rerank → generation orchestration | `src/main/java/io/github/isinghayush007/hybridrag/answer/GroundedAnswerService.java` |
| Citation validation | `src/main/java/io/github/isinghayush007/hybridrag/answer/CitationValidator.java` |
| Runtime configuration | `src/main/resources/application.yml` |
| Retrieval and answer evaluation | [EVALUATION.md](EVALUATION.md) |
| Local end-to-end workflow | [PLAYBOOK.md](PLAYBOOK.md) |

---

## 12. What to remember

1. **RAG separates knowledge from reasoning.** The indexes supply knowledge;
   the language model reasons over a small reading list.
2. **Chunking is a retrieval decision.** It determines what a vector can mean,
   what BM25 can match, and what a citation can point to.
3. **BM25 and dense retrieval are complementary.** One is strong on exact
   terms; the other is strong on semantic similarity.
4. **RRF combines rankings, not incompatible raw scores.** It is a simple way
   to reward agreement without pretending BM25 and cosine share a scale.
5. **Cosine similarity is a first-stage tool.** A joint query–passage reranker
   is better suited to selecting the final evidence.
6. **Generation needs a contract.** Source-only prompting, citation validation,
   bounded repair, and abstention turn a fluent model into a more accountable
   component.
7. **Every added stage must earn its place.** Measure recall, ranking quality,
   answer quality, latency, and cost.

---

## Further reading

These references informed the concepts behind this guide; the explanations and
examples above are written around this implementation.

- **Chip Huyen, _AI Engineering: Building Applications with Foundation Models_
  (O'Reilly).** A systems-oriented treatment of foundation-model applications,
  including retrieval, evaluation, and the trade-offs involved in production
  design.
- **Jay Alammar and Maarten Grootendorst, _Hands-On Large Language Models_
  (O'Reilly).** A practical, visual path through language-model concepts,
  embeddings, semantic search, and retrieval.
- **Patrick Lewis et al., ["Retrieval-Augmented Generation for
  Knowledge-Intensive NLP Tasks"](https://arxiv.org/abs/2005.11401) (2020).**
  The paper that introduced the RAG formulation.
- **Gordon V. Cormack, Charles L. A. Clarke, and Stefan Büttcher,
  ["Reciprocal Rank Fusion outperforms Condorcet and individual Rank Learning
  Methods"](https://doi.org/10.1145/1571941.1572114) (2009).** The original RRF
  reference.
- **Stephen Robertson and Hugo Zaragoza, ["The Probabilistic Relevance
  Framework: BM25 and Beyond"](https://doi.org/10.1561/1500000019) (2009).**
  A deeper treatment of the probabilistic model behind BM25.
- **[Apache Lucene `BM25Similarity`](https://lucene.apache.org/core/9_12_1/core/org/apache/lucene/search/similarities/BM25Similarity.html),
  [Qdrant documentation](https://qdrant.tech/documentation/), and
  [Cohere Rerank documentation](https://docs.cohere.com/docs/rerank-overview).**
  Implementation-level references for the three retrieval/reranking
  technologies used here.
