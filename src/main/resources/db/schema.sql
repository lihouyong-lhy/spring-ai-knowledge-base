CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS kb_document (
    id           BIGSERIAL PRIMARY KEY,
    doc_key      VARCHAR(128) NOT NULL,
    title        VARCHAR(512) NOT NULL,
    source_path  VARCHAR(1024),
    version      VARCHAR(32)  NOT NULL DEFAULT '1.0',
    access_scope VARCHAR(64)  NOT NULL DEFAULT 'public',
    checksum     VARCHAR(64),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (doc_key, version)
    );

CREATE TABLE IF NOT EXISTS kb_chunk (
    id          BIGSERIAL PRIMARY KEY,
    doc_id      BIGINT NOT NULL REFERENCES kb_document(id) ON DELETE CASCADE,
    chunk_index INT    NOT NULL,
    content     TEXT   NOT NULL,
    page_no     INT,
    section     VARCHAR(512),
    embedding   vector(1024),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (doc_id, chunk_index)
    );

CREATE INDEX IF NOT EXISTS idx_kb_chunk_doc ON kb_chunk(doc_id);