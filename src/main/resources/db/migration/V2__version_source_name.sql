ALTER TABLE document_versions ADD COLUMN source_name TEXT;

UPDATE document_versions v
SET source_name = d.source_name
FROM documents d
WHERE d.document_id = v.document_id;

ALTER TABLE document_versions ALTER COLUMN source_name SET NOT NULL;