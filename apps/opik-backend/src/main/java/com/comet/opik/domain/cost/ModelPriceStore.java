package com.comet.opik.domain.cost;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jdbi.v3.core.Handle;

import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The reads and writes of an organization's price rows, on a handle the caller's transaction owns. A replace locks
 * the organization's list header first, so two saves of one list run one after the other.
 */
@RequiredArgsConstructor
class ModelPriceStore {

    private final @NonNull Supplier<UUID> newId;

    ModelPriceList load(@NonNull Handle handle, @NonNull String organizationId) {
        var stored = findRows(handle, organizationId);
        return ModelPriceList.builder()
                .organizationId(organizationId)
                .version(stored.version())
                .rows(stored.rows().stream().map(ModelPriceRow::price).toList())
                .fields(stored.fields().stream().map(ModelPriceFieldRow::field).toList())
                .build();
    }

    // Every save writes its changes to the history under the version it creates, so each row's and field's last change
    // up to a version, unless it deleted them, is the list at that version.
    ModelPriceList loadAt(@NonNull Handle handle, @NonNull String organizationId, long listVersion) {
        var dao = handle.attach(ModelPriceDAO.class);
        return ModelPriceList.builder()
                .organizationId(organizationId)
                .version(listVersion)
                .rows(dao.findSnapshotsAt(organizationId, ModelPriceHistoryEntity.PRICE.getValue(), listVersion)
                        .stream()
                        .map(snapshot -> ModelPriceHistorySnapshot.draftOf(snapshot).price())
                        .sorted(Comparator.comparing(CustomModelPrice::modelName)
                                .thenComparing(CustomModelPrice::provider))
                        .toList())
                .fields(dao.findSnapshotsAt(organizationId, ModelPriceHistoryEntity.FIELD.getValue(), listVersion)
                        .stream()
                        .map(ModelPriceHistorySnapshot::fieldOf)
                        .sorted(Comparator.comparing(ModelPriceField::fieldKey))
                        .toList())
                .build();
    }

    ModelPriceRows findRows(@NonNull Handle handle, @NonNull String organizationId) {
        var dao = handle.attach(ModelPriceDAO.class);
        long version = dao.findVersion(organizationId).orElse(0L);
        return ModelPriceRows.builder()
                .version(version)
                .rows(dao.findRows(organizationId))
                .fields(dao.findFields(organizationId))
                .build();
    }

    ModelPriceHistoryPage findHistory(@NonNull Handle handle, @NonNull String organizationId, int page, int size) {
        var dao = handle.attach(ModelPriceDAO.class);
        return ModelPriceHistoryPage.builder()
                .page(page)
                .total(dao.countHistory(organizationId))
                .rows(dao.findHistory(organizationId, size, (long) (page - 1) * size))
                .build();
    }

    /**
     * Replaces the rows, and the priced fields when {@code fields} isn't null. Rows sent without custom rates keep the
     * saved ones, and every rate is checked against the fields the save leaves, all under the list lock, so a field
     * deleted by a concurrent save can't be left rated.
     */
    ModelPriceReplaceResult replaceAll(@NonNull Handle handle, @NonNull String organizationId,
            @NonNull List<JsonNode> sentRows, @NonNull List<ModelPriceDraft> drafts,
            @Nullable List<ModelPriceField> fields, @Nullable Long expectedVersion, @NonNull String userName) {
        var dao = handle.attach(ModelPriceDAO.class);
        dao.lockOrCreateList(organizationId, userName);
        long current = dao.lockList(organizationId);
        checkExpectedVersion(expectedVersion, current);
        var planned = plan(dao, organizationId, sentRows, drafts, fields);
        var diff = planned.diff();
        var fieldDiff = planned.fieldDiff();
        if (diff.isEmpty() && fieldDiff.isEmpty()) {
            return unsaved(current, diff, fieldDiff);
        }
        long version = current + 1;
        List<UUID> createdFieldIds = fieldDiff.created().stream().map(field -> newId.get()).toList();
        if (!fieldDiff.created().isEmpty()) {
            dao.insertFields(organizationId, createdFieldIds, fieldDiff.created(), userName);
        }
        if (!fieldDiff.updated().isEmpty()) {
            dao.updateFields(organizationId,
                    fieldDiff.updated().stream().map(change -> change.before().id()).toList(),
                    fieldDiff.updated().stream().map(PricedFieldChange::after).toList(), userName);
        }
        if (!fieldDiff.deleted().isEmpty()) {
            dao.deleteFields(organizationId, fieldDiff.deleted().stream().map(ModelPriceFieldRow::id).toList());
        }
        List<UUID> createdIds = diff.created().stream().map(draft -> newId.get()).toList();
        if (!diff.created().isEmpty()) {
            dao.insertRows(organizationId, createdIds, diff.created(), ratesJson(diff.created()), userName);
        }
        if (!diff.updated().isEmpty()) {
            var after = diff.updated().stream().map(ModelPriceChange::after).toList();
            dao.updateRows(organizationId, diff.updated().stream().map(change -> change.before().id()).toList(),
                    after, ratesJson(after), userName);
        }
        if (!diff.deleted().isEmpty()) {
            dao.deleteRows(organizationId, diff.deleted().stream().map(ModelPriceRow::id).toList());
        }
        var history = new ArrayList<>(historyOf(diff, createdIds));
        history.addAll(fieldHistoryOf(fieldDiff, createdFieldIds));
        dao.insertHistory(organizationId, version, history, userName);
        dao.updateList(organizationId, version, userName);
        return ModelPriceReplaceResult.builder()
                .version(version)
                .saved(true)
                .diff(diff)
                .fieldDiff(fieldDiff)
                .warnings(List.of())
                .build();
    }

    ModelPriceReplaceResult previewReplaceAll(@NonNull Handle handle, @NonNull String organizationId,
            @NonNull List<JsonNode> sentRows, @NonNull List<ModelPriceDraft> drafts,
            @Nullable List<ModelPriceField> fields, @Nullable Long expectedVersion) {
        var dao = handle.attach(ModelPriceDAO.class);
        long current = dao.findVersion(organizationId).orElse(0L);
        checkExpectedVersion(expectedVersion, current);
        var planned = plan(dao, organizationId, sentRows, drafts, fields);
        return unsaved(current, planned.diff(), planned.fieldDiff());
    }

    @Builder(toBuilder = true)
    private record Planned(@NonNull ModelPriceDiff diff, @NonNull ModelPriceFieldDiff fieldDiff) {
    }

    private Planned plan(ModelPriceDAO dao, String organizationId, List<JsonNode> sentRows,
            List<ModelPriceDraft> drafts, @Nullable List<ModelPriceField> fields) {
        List<ModelPriceRow> storedRows = dao.findRows(organizationId);
        List<ModelPriceFieldRow> storedFields = dao.findFields(organizationId);
        List<ModelPriceDraft> complete = ModelPriceDiff.keepOmittedRates(storedRows, drafts);
        var errors = new ArrayList<>(CustomModelPriceValidator.checkSavedRows(complete, fields,
                storedFields.stream().map(ModelPriceFieldRow::field).toList()));
        errors.addAll(CustomModelPriceValidator.checkNewZeroRates(sentRows, complete, storedRows));
        if (!errors.isEmpty()) {
            throw new ModelPriceValidationException(CustomModelPriceValidator.Result.builder()
                    .rows(List.of())
                    .errors(errors)
                    .warnings(List.of())
                    .build());
        }
        var fieldDiff = fields == null
                ? ModelPriceFieldDiff.NONE.toBuilder().unchanged(storedFields).build()
                : ModelPriceFieldDiff.of(storedFields, fields);
        return Planned.builder().diff(ModelPriceDiff.of(storedRows, complete)).fieldDiff(fieldDiff).build();
    }

    private static List<String> ratesJson(List<ModelPriceDraft> drafts) {
        // Stream.toList, as a row with no rates binds NULL and List.copyOf would refuse it.
        return drafts.stream().map(draft -> CustomRatesColumn.toJson(draft.price().customRates())).toList();
    }

    private static ModelPriceReplaceResult unsaved(long version, ModelPriceDiff diff,
            ModelPriceFieldDiff fieldDiff) {
        return ModelPriceReplaceResult.builder()
                .version(version)
                .saved(false)
                .diff(diff)
                .fieldDiff(fieldDiff)
                .warnings(List.of())
                .build();
    }

    private void checkExpectedVersion(@Nullable Long expectedVersion, long current) {
        if (expectedVersion != null && expectedVersion != current) {
            throw new ClientErrorException(
                    "The price list changed since version %d; it is now at version %d. Export it again and retry"
                            .formatted(expectedVersion, current),
                    Response.Status.CONFLICT);
        }
    }

    private List<ModelPriceHistoryEntry> historyOf(ModelPriceDiff diff, List<UUID> createdIds) {
        var entries = new ArrayList<ModelPriceHistoryEntry>();
        for (int i = 0; i < createdIds.size(); i++) {
            var created = diff.created().get(i);
            entries.add(historyEntry(createdIds.get(i), ModelPriceHistoryAction.CREATED)
                    .afterRow(ModelPriceHistorySnapshot.jsonOf(created.price(), created.note()))
                    .build());
        }
        diff.updated().forEach(change -> entries.add(
                historyEntry(change.before().id(), ModelPriceHistoryAction.UPDATED)
                        .beforeRow(ModelPriceHistorySnapshot.jsonOf(change.before().price(), change.before().note()))
                        .afterRow(ModelPriceHistorySnapshot.jsonOf(change.after().price(), change.after().note()))
                        .build()));
        diff.deleted().forEach(row -> entries.add(historyEntry(row.id(), ModelPriceHistoryAction.DELETED)
                .beforeRow(ModelPriceHistorySnapshot.jsonOf(row.price(), row.note()))
                .build()));
        return entries;
    }

    private List<ModelPriceHistoryEntry> fieldHistoryOf(ModelPriceFieldDiff diff, List<UUID> createdIds) {
        var entries = new ArrayList<ModelPriceHistoryEntry>();
        for (int i = 0; i < createdIds.size(); i++) {
            entries.add(historyEntry(createdIds.get(i), ModelPriceHistoryAction.CREATED, ModelPriceHistoryEntity.FIELD)
                    .afterRow(ModelPriceHistorySnapshot.fieldJsonOf(diff.created().get(i)))
                    .build());
        }
        diff.updated().forEach(change -> entries.add(
                historyEntry(change.before().id(), ModelPriceHistoryAction.UPDATED, ModelPriceHistoryEntity.FIELD)
                        .beforeRow(ModelPriceHistorySnapshot.fieldJsonOf(change.before().field()))
                        .afterRow(ModelPriceHistorySnapshot.fieldJsonOf(change.after()))
                        .build()));
        diff.deleted().forEach(row -> entries.add(
                historyEntry(row.id(), ModelPriceHistoryAction.DELETED, ModelPriceHistoryEntity.FIELD)
                        .beforeRow(ModelPriceHistorySnapshot.fieldJsonOf(row.field()))
                        .build()));
        return entries;
    }

    private ModelPriceHistoryEntry.ModelPriceHistoryEntryBuilder historyEntry(UUID rowId,
            ModelPriceHistoryAction action) {
        return historyEntry(rowId, action, ModelPriceHistoryEntity.PRICE);
    }

    private ModelPriceHistoryEntry.ModelPriceHistoryEntryBuilder historyEntry(UUID rowId,
            ModelPriceHistoryAction action, ModelPriceHistoryEntity entity) {
        return ModelPriceHistoryEntry.builder().id(newId.get()).rowId(rowId).action(action).entity(entity);
    }
}
