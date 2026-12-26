CREATE TABLE index_manifests (
    index_config_hash VARCHAR(64) PRIMARY KEY,
    parser_version VARCHAR(64) NOT NULL,
    chunking_strategy VARCHAR(128) NOT NULL,
    max_tokens INTEGER NOT NULL,
    overlap_tokens INTEGER NOT NULL,
    embedding_model VARCHAR(128) NOT NULL,
    embedding_dimension INTEGER NOT NULL,
    qdrant_collection VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE documents (
    document_id VARCHAR(64) PRIMARY KEY,
    source_uri TEXT NOT NULL UNIQUE,
    source_name TEXT NOT NULL,
    content_sha256 VARCHAR(64) NOT NULL,
    active_version_id VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE document_versions (
    version_id VARCHAR(64) PRIMARY KEY,
    version_seq BIGINT GENERATED ALWAYS AS IDENTITY,
    document_id VARCHAR(64) NOT NULL REFERENCES documents(document_id),
    content_sha256 VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    parser_version VARCHAR(64) NOT NULL,
    chunking_strategy VARCHAR(128) NOT NULL,
    index_config_hash VARCHAR(64) NOT NULL REFERENCES index_manifests(index_config_hash),
    chunk_count INTEGER,
    error_code VARCHAR(64),
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ready_at TIMESTAMPTZ,
    UNIQUE (document_id, content_sha256, index_config_hash),
    UNIQUE (document_id, version_id)
);

ALTER TABLE documents
    ADD CONSTRAINT fk_documents_active_version
    FOREIGN KEY (document_id, active_version_id)
    REFERENCES document_versions(document_id, version_id);

CREATE INDEX idx_document_versions_document_id ON document_versions(document_id);
CREATE INDEX idx_document_versions_status ON document_versions(status);

CREATE TABLE ingestion_runs (
    run_id VARCHAR(64) PRIMARY KEY,
    version_id VARCHAR(64) NOT NULL REFERENCES document_versions(version_id),
    status VARCHAR(32) NOT NULL,
    attempt INTEGER NOT NULL DEFAULT 1,
    error_code VARCHAR(64),
    error_message TEXT,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);

CREATE INDEX idx_ingestion_runs_version_id ON ingestion_runs(version_id);