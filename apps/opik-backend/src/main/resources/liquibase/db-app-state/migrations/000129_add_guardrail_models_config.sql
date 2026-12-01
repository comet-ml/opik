--liquibase formatted sql
--changeset aliaksandrk:000129_add_guardrail_models_config_add
--comment: Add guardrail_models.config, what a model's classifier is asked (OPIK-9373)

-- config holds what the classifier is asked, {"version": 1, "prompt": "..."}, as the online evaluators' code column
-- holds theirs: later settings, such as what "yes" and "no" mean, become keys with no migration, and a later shape
-- raises the version. MySQL commits each DDL statement on its own, so each step is its own changeset, which a retry
-- after a failure runs again from its start.
ALTER TABLE guardrail_models ADD COLUMN config JSON NULL AFTER description;

--rollback ALTER TABLE guardrail_models DROP COLUMN config;

--changeset aliaksandrk:000129_add_guardrail_models_config_fill
--comment: Make each model's description its prompt, require config and make the description optional (OPIK-9373)

-- 000118 rendered the question from the description; it is the prompt now, so existing models keep their description
-- as their prompt. The description becomes an optional note for people, which no check reads. Only models with no
-- config are filled, so running this again after its rollback keeps every prompt set since.
--
-- Its rollback leaves the code before this migration working, even with config still in place: every model gets its
-- current prompt back as its description, which that code asks the classifier, cut to the description's 1,000
-- characters, and config takes no value again, as that code saves none. The description stays optional, since making
-- it so is an in-place change.
UPDATE guardrail_models SET config = JSON_OBJECT('version', 1, 'prompt', description) WHERE config IS NULL;
ALTER TABLE guardrail_models
    MODIFY COLUMN config JSON NOT NULL,
    MODIFY COLUMN description VARCHAR(1000) NULL;

--rollback UPDATE guardrail_models SET description = LEFT(config->>'$.prompt', 1000);
--rollback ALTER TABLE guardrail_models MODIFY COLUMN config JSON NULL;
