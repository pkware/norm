CREATE TABLE backlog (
  id BIGSERIAL PRIMARY KEY,
  kind TEXT NOT NULL,
  datastore_id BIGINT NOT NULL,
  path TEXT NOT NULL,
  claimed BOOLEAN NOT NULL DEFAULT FALSE,
  completed_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX backlog_open_entry ON backlog (kind, datastore_id, path)
  WHERE NOT claimed AND completed_at IS NULL;

CREATE TABLE partial_listing (
  backlog_id BIGINT NOT NULL REFERENCES backlog (id),
  page_token TEXT NOT NULL,
  accumulated_item_count BIGINT NOT NULL,
  accumulated_total_bytes BIGINT NOT NULL
);
