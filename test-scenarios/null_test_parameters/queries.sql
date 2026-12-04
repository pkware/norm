-- name: enqueueFrontierEntry :execrows
WITH inserted AS (
  INSERT INTO backlog (kind, datastore_id, path)
  VALUES (:kind, :datastoreId, :path)
  ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
  RETURNING id
)
INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
SELECT id, :pageToken, :accumulatedItemCount, :accumulatedTotalBytes
FROM inserted
WHERE CAST(:pageToken AS text) IS NOT NULL;
