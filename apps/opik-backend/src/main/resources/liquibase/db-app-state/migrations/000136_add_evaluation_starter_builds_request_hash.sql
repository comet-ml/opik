--liquibase formatted sql
--changeset avinahradau:000136_add_evaluation_starter_builds_request_hash
--comment: Add the hash of the create request sent with a client_id, to tell a repeat from another request

-- SHA-256 in hex. NULL for a row without a client_id, and for one written before this column.
ALTER TABLE evaluation_starter_builds ADD COLUMN request_hash CHAR(64) NULL AFTER client_id;

--rollback ALTER TABLE evaluation_starter_builds DROP COLUMN request_hash;

