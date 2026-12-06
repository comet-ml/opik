--liquibase formatted sql
--changeset aadereiko:000132_create_model_price_fields
--comment: Create model_price_fields, the usage keys an organization prices with custom rates (OPIK-8626)

-- One row per usage key the organization prices, such as video_duration_seconds or web_search_requests. Rows rate
-- a field by its key in model_prices.custom_rates. No foreign key, like the other model price tables: the service
-- writes them in one transaction, under the model_price_lists lock.
CREATE TABLE IF NOT EXISTS model_price_fields
(
    id              CHAR(36)                       NOT NULL,
    organization_id VARCHAR(150)                   NOT NULL,
    -- The usage key as spans carry it. Binary, so keys that differ only in case stay two fields, as usage keys do.
    field_key       VARCHAR(100) COLLATE utf8mb4_bin NOT NULL,
    label           VARCHAR(100)                   NOT NULL,
    -- Strings, not ENUMs: a new category or unit is a code change only. The service checks the values.
    category        VARCHAR(32)                    NOT NULL,
    unit            VARCHAR(32)                    NOT NULL,
    -- Rates on rows are quoted per this many units: 1 for per second, 1000 for per 1K requests.
    rate_per        BIGINT                         NOT NULL DEFAULT 1,
    -- none, input or output: input and output carve the units out of the tokens already counted there.
    part_of         VARCHAR(16)                    NOT NULL DEFAULT 'none',
    note            VARCHAR(500)                   NULL,
    created_at      TIMESTAMP(6)                   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_by      VARCHAR(100)                   NOT NULL DEFAULT 'admin',
    last_updated_at TIMESTAMP(6)                   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_by VARCHAR(100)                   NOT NULL DEFAULT 'admin',

    CONSTRAINT model_price_fields_pk PRIMARY KEY (id),
    -- Also serves the per-organization read, through its organization_id prefix.
    CONSTRAINT model_price_fields_org_key_uk UNIQUE (organization_id, field_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci;

--rollback DROP TABLE IF EXISTS model_price_fields;

--changeset aadereiko:000132_add_model_prices_custom_rates
--comment: Add the custom rates a price row sets (OPIK-8626)

-- [{"field_key": "video_duration_seconds", "rate": "0.1"}], sorted by key; NULL for a row without custom rates, which
-- every row saved before this change is. Rates are strings, so no digit of a DECIMAL rate is lost.
ALTER TABLE model_prices ADD COLUMN custom_rates JSON NULL AFTER cache_write_price;

--rollback ALTER TABLE model_prices DROP COLUMN custom_rates;

--changeset aadereiko:000132_add_model_prices_history_entity
--comment: Let model price history also record changes to priced fields (OPIK-8626)

-- price: before_row and after_row hold a price row, as before; field: they hold a priced field.
ALTER TABLE model_prices_history ADD COLUMN entity ENUM ('price', 'field') NOT NULL DEFAULT 'price' AFTER action;

--rollback ALTER TABLE model_prices_history DROP COLUMN entity;
