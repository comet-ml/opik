--liquibase formatted sql
--changeset jackc:000154_add_generated_assertion_source
--comment: Allow 'generated' as an assertion_results.source value so assertions produced by the test suite's agent-generated assertion step can be labelled. Existing enum values keep their numbers.

ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.assertion_results ON CLUSTER '{cluster}'
    MODIFY COLUMN source Enum8('sdk' = 1, 'ui' = 2, 'online_scoring' = 3, 'generated' = 4);

--rollback ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.assertion_results ON CLUSTER '{cluster}' DELETE WHERE source = 'generated'; ALTER TABLE ${ANALYTICS_DB_DATABASE_NAME}.assertion_results ON CLUSTER '{cluster}' MODIFY COLUMN source Enum8('sdk' = 1, 'ui' = 2, 'online_scoring' = 3);
