--liquibase formatted sql
--changeset aliaksandrk:000129_add_guardrail_models_config_add
--comment: Add guardrail_models.config, what a model's classifier is asked (OPIK-9373)

-- config holds what the classifier is asked, {"version": 1, "prompt": "..."}, as the online evaluators' code column
-- holds theirs: later settings, such as what "yes" and "no" mean, become keys with no migration, and a later shape
-- raises the version. MySQL commits each DDL statement on its own, so each step is its own changeset, which a retry
-- after a failure runs again from its start.
--
-- Before dropping config, the rollback gives every model its current prompt back as its description, which the
-- previous code asks the classifier, so a prompt edited after the deploy survives, cut to the description's 1,000
-- characters.
ALTER TABLE guardrail_models ADD COLUMN config JSON NULL AFTER description;

--rollback UPDATE guardrail_models SET description = LEFT(config->>'$.prompt', 1000);
--rollback ALTER TABLE guardrail_models DROP COLUMN config;

--changeset aliaksandrk:000129_add_guardrail_models_config_fill
--comment: Make each model's description its prompt, require config and make the description optional (OPIK-9373)

-- 000118 rendered the question from the description; it is the prompt now, so existing models keep their description
-- as their prompt. The description becomes an optional note for people, which no check reads.
--
-- The rollback is empty: making the description nullable is an in-place change, which stays. The _add rollback gives
-- every model a description again and drops config.
UPDATE guardrail_models SET config = JSON_OBJECT('version', 1, 'prompt', description);
ALTER TABLE guardrail_models
    MODIFY COLUMN config JSON NOT NULL,
    MODIFY COLUMN description VARCHAR(1000) NULL;

--rollback empty
