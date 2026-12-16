package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.CustomModelPriceKindMapper;
import com.comet.opik.infrastructure.db.ModelPriceHistoryActionMapper;
import com.comet.opik.infrastructure.db.UUIDArgumentFactory;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.stringtemplate4.UseStringTemplateEngine;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RegisterArgumentFactory(UUIDArgumentFactory.class)
@RegisterArgumentFactory(CustomModelPriceKindMapper.class)
@RegisterArgumentFactory(ModelPriceHistoryActionMapper.class)
@RegisterRowMapper(ModelPriceDAO.ModelPriceRowMapper.class)
@RegisterRowMapper(ModelPriceDAO.ModelPriceHistoryRowMapper.class)
@RegisterRowMapper(ModelPriceDAO.ModelPriceFieldRowMapper.class)
interface ModelPriceDAO {

    // Not INSERT IGNORE: on an existing row that takes a shared lock, and two saves holding one each then deadlock on
    // the FOR UPDATE below. ON DUPLICATE KEY UPDATE takes the exclusive lock at once, so the second save waits.
    @SqlUpdate("""
            INSERT INTO model_price_lists (organization_id, created_by, last_updated_by)
            VALUES (:organizationId, :userName, :userName)
            ON DUPLICATE KEY UPDATE version = version
            """)
    void lockOrCreateList(@Bind("organizationId") String organizationId, @Bind("userName") String userName);

    @SqlQuery("""
            SELECT version
            FROM model_price_lists
            WHERE organization_id = :organizationId
            FOR UPDATE
            """)
    long lockList(@Bind("organizationId") String organizationId);

    @SqlQuery("""
            SELECT version
            FROM model_price_lists
            WHERE organization_id = :organizationId
            """)
    Optional<Long> findVersion(@Bind("organizationId") String organizationId);

    @SqlUpdate("""
            UPDATE model_price_lists
            SET version = :version, last_updated_by = :userName
            WHERE organization_id = :organizationId
            """)
    void updateList(@Bind("organizationId") String organizationId, @Bind("version") long version,
            @Bind("userName") String userName);

    @SqlQuery("""
            SELECT id, model_name, provider, kind, input_price, output_price, cache_read_price, cache_write_price,
                alias_model_name, alias_provider, custom_rates, note, created_at, created_by, last_updated_at,
                last_updated_by
            FROM model_prices
            WHERE organization_id = :organizationId
            ORDER BY model_name, provider
            """)
    List<ModelPriceRow> findRows(@Bind("organizationId") String organizationId);

    @SqlBatch("""
            INSERT INTO model_prices (id, organization_id, model_name, provider, kind, input_price, output_price,
                cache_read_price, cache_write_price, alias_model_name, alias_provider, custom_rates, note, created_by,
                last_updated_by)
            VALUES (:id, :organizationId, :draft.price.modelName, :draft.price.provider, :draft.price.kind,
                :draft.price.inputPerMillion, :draft.price.outputPerMillion, :draft.price.cacheReadPerMillion,
                :draft.price.cacheWritePerMillion, :draft.price.aliasModelName, :draft.price.aliasProvider,
                :customRates, :draft.note, :userName, :userName)
            """)
    void insertRows(@Bind("organizationId") String organizationId, @Bind("id") List<UUID> ids,
            @BindMethods("draft") List<ModelPriceDraft> drafts, @Bind("customRates") List<String> customRates,
            @Bind("userName") String userName);

    @SqlBatch("""
            UPDATE model_prices
            SET model_name = :draft.price.modelName, kind = :draft.price.kind,
                input_price = :draft.price.inputPerMillion,
                output_price = :draft.price.outputPerMillion, cache_read_price = :draft.price.cacheReadPerMillion,
                cache_write_price = :draft.price.cacheWritePerMillion, alias_model_name = :draft.price.aliasModelName,
                alias_provider = :draft.price.aliasProvider, custom_rates = :customRates, note = :draft.note,
                last_updated_by = :userName
            WHERE id = :id AND organization_id = :organizationId
            """)
    void updateRows(@Bind("organizationId") String organizationId, @Bind("id") List<UUID> ids,
            @BindMethods("draft") List<ModelPriceDraft> drafts, @Bind("customRates") List<String> customRates,
            @Bind("userName") String userName);

    @SqlQuery("""
            SELECT id, field_key, label, category, unit, rate_per, note, created_at, created_by,
                last_updated_at, last_updated_by
            FROM model_price_fields
            WHERE organization_id = :organizationId
            ORDER BY field_key
            """)
    List<ModelPriceFieldRow> findFields(@Bind("organizationId") String organizationId);

    @SqlBatch("""
            INSERT INTO model_price_fields (id, organization_id, field_key, label, category, unit, rate_per, note,
                created_by, last_updated_by)
            VALUES (:id, :organizationId, :field.fieldKey, :field.label, :field.categoryValue, :field.unitValue,
                :field.ratePer, :field.note, :userName, :userName)
            """)
    void insertFields(@Bind("organizationId") String organizationId, @Bind("id") List<UUID> ids,
            @BindMethods("field") List<ModelPriceField> fields, @Bind("userName") String userName);

    @SqlBatch("""
            UPDATE model_price_fields
            SET label = :field.label, category = :field.categoryValue, unit = :field.unitValue,
                rate_per = :field.ratePer, note = :field.note,
                last_updated_by = :userName
            WHERE id = :id AND organization_id = :organizationId
            """)
    void updateFields(@Bind("organizationId") String organizationId, @Bind("id") List<UUID> ids,
            @BindMethods("field") List<ModelPriceField> fields, @Bind("userName") String userName);

    @SqlUpdate("""
            DELETE FROM model_price_fields
            WHERE organization_id = :organizationId AND id IN (<ids>)
            """)
    @UseStringTemplateEngine
    void deleteFields(@Bind("organizationId") String organizationId, @BindList("ids") List<UUID> ids);

    @SqlUpdate("""
            DELETE FROM model_prices
            WHERE organization_id = :organizationId AND id IN (<ids>)
            """)
    @UseStringTemplateEngine
    void deleteRows(@Bind("organizationId") String organizationId, @BindList("ids") List<UUID> ids);

    @SqlBatch("""
            INSERT INTO model_prices_history (id, organization_id, list_version, row_id, action, entity, before_row,
                after_row, created_by)
            VALUES (:entry.id, :organizationId, :listVersion, :entry.rowId, :entry.action, :entry.entityValue,
                :entry.beforeRow, :entry.afterRow, :userName)
            """)
    void insertHistory(@Bind("organizationId") String organizationId, @Bind("listVersion") long listVersion,
            @BindMethods("entry") List<ModelPriceHistoryEntry> entries, @Bind("userName") String userName);

    @SqlQuery("""
            SELECT list_version, row_id, action, entity, before_row, after_row, created_at, created_by
            FROM model_prices_history
            WHERE organization_id = :organizationId
            ORDER BY list_version DESC, created_at DESC, id
            LIMIT :limit OFFSET :offset
            """)
    List<ModelPriceHistoryRow> findHistory(@Bind("organizationId") String organizationId, @Bind("limit") int limit,
            @Bind("offset") long offset);

    @SqlQuery("""
            SELECT after_row
            FROM (
                SELECT action, after_row,
                    ROW_NUMBER() OVER (PARTITION BY row_id ORDER BY list_version DESC) AS change_rank
                FROM model_prices_history
                WHERE organization_id = :organizationId AND entity = :entity AND list_version <= :listVersion
            ) changes
            WHERE change_rank = 1 AND action <> 'deleted'
            """)
    List<String> findSnapshotsAt(@Bind("organizationId") String organizationId, @Bind("entity") String entity,
            @Bind("listVersion") long listVersion);

    @SqlQuery("""
            SELECT COUNT(*)
            FROM model_prices_history
            WHERE organization_id = :organizationId
            """)
    long countHistory(@Bind("organizationId") String organizationId);

    class ModelPriceRowMapper implements RowMapper<ModelPriceRow> {

        @Override
        public ModelPriceRow map(ResultSet rs, StatementContext ctx) throws SQLException {
            return ModelPriceRow.builder()
                    .id(UUID.fromString(rs.getString("id")))
                    .price(CustomModelPrice.builder()
                            .modelName(rs.getString("model_name"))
                            .provider(rs.getString("provider"))
                            .kind(CustomModelPrice.Kind.fromString(rs.getString("kind")))
                            .inputPerMillion(rs.getBigDecimal("input_price"))
                            .outputPerMillion(rs.getBigDecimal("output_price"))
                            .cacheReadPerMillion(rs.getBigDecimal("cache_read_price"))
                            .cacheWritePerMillion(rs.getBigDecimal("cache_write_price"))
                            .aliasModelName(rs.getString("alias_model_name"))
                            .aliasProvider(rs.getString("alias_provider"))
                            .customRates(CustomRatesColumn.fromJson(rs.getString("custom_rates")))
                            .build())
                    .note(rs.getString("note"))
                    .createdAt(rs.getTimestamp("created_at").toInstant())
                    .createdBy(rs.getString("created_by"))
                    .lastUpdatedAt(rs.getTimestamp("last_updated_at").toInstant())
                    .lastUpdatedBy(rs.getString("last_updated_by"))
                    .build();
        }
    }

    class ModelPriceHistoryRowMapper implements RowMapper<ModelPriceHistoryRow> {

        @Override
        public ModelPriceHistoryRow map(ResultSet rs, StatementContext ctx) throws SQLException {
            var entity = ModelPriceHistoryEntity.fromString(rs.getString("entity"));
            boolean field = entity == ModelPriceHistoryEntity.FIELD;
            String before = rs.getString("before_row");
            String after = rs.getString("after_row");
            return ModelPriceHistoryRow.builder()
                    .listVersion(rs.getLong("list_version"))
                    .rowId(UUID.fromString(rs.getString("row_id")))
                    .action(ModelPriceHistoryAction.fromString(rs.getString("action")))
                    .entity(entity)
                    .before(field ? null : ModelPriceHistorySnapshot.draftOf(before))
                    .after(field ? null : ModelPriceHistorySnapshot.draftOf(after))
                    .beforeField(field ? ModelPriceHistorySnapshot.fieldOf(before) : null)
                    .afterField(field ? ModelPriceHistorySnapshot.fieldOf(after) : null)
                    .createdAt(rs.getTimestamp("created_at").toInstant())
                    .createdBy(rs.getString("created_by"))
                    .build();
        }
    }

    class ModelPriceFieldRowMapper implements RowMapper<ModelPriceFieldRow> {

        @Override
        public ModelPriceFieldRow map(ResultSet rs, StatementContext ctx) throws SQLException {
            return ModelPriceFieldRow.builder()
                    .id(UUID.fromString(rs.getString("id")))
                    .field(ModelPriceField.builder()
                            .fieldKey(rs.getString("field_key"))
                            .label(rs.getString("label"))
                            .category(PricedFieldCategory.fromString(rs.getString("category")))
                            .unit(PricedFieldUnit.fromString(rs.getString("unit")))
                            .ratePer(rs.getLong("rate_per"))
                            .note(rs.getString("note"))
                            .build())
                    .createdAt(rs.getTimestamp("created_at").toInstant())
                    .createdBy(rs.getString("created_by"))
                    .lastUpdatedAt(rs.getTimestamp("last_updated_at").toInstant())
                    .lastUpdatedBy(rs.getString("last_updated_by"))
                    .build();
        }
    }
}
