-- name: getReading :one
SELECT * FROM reading WHERE id = ?;

-- name: addReading :execrows
INSERT INTO reading (id, value) VALUES (?, ?);
