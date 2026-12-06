package com.comet.opik.domain.cost;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jdbi.v3.core.Handle;

import javax.annotation.Nullable;

import java.util.ArrayList;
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
                .build();
    }

    ModelPriceRows findRows(@NonNull Handle handle, @NonNull String organizationId) {
        var dao = handle.attach(ModelPriceDAO.class);
        long version = dao.findVersion(organizationId).orElse(0L);
        return ModelPriceRows.builder().version(version).rows(dao.findRows(organizationId)).build();
    }

    ModelPriceHistoryPage findHistory(@NonNull Handle handle, @NonNull String organizationId, int page, int size) {
        var dao = handle.attach(ModelPriceDAO.class);
        return ModelPriceHistoryPage.builder()
                .page(page)
                .total(dao.countHistory(organizationId))
                .rows(dao.findHistory(organizationId, size, (long) (page - 1) * size))
                .build();
    }

    /** Locks the list, as a replace in the same transaction does, and returns the rows saved under that lock. */
    ModelPriceRows lockRows(@NonNull Handle handle, @NonNull String organizationId, @NonNull String userName) {
        var dao = handle.attach(ModelPriceDAO.class);
        dao.lockOrCreateList(organizationId, userName);
        long version = dao.lockList(organizationId);
        return ModelPriceRows.builder().version(version).rows(dao.findRows(organizationId)).build();
    }

    ModelPriceReplaceResult replaceAll(@NonNull Handle handle, @NonNull String organizationId,
            @NonNull List<ModelPriceDraft> drafts, @Nullable Long expectedVersion, @NonNull String userName) {
        var dao = handle.attach(ModelPriceDAO.class);
        dao.lockOrCreateList(organizationId, userName);
        long current = dao.lockList(organizationId);
        checkExpectedVersion(expectedVersion, current);
        var diff = ModelPriceDiff.of(dao.findRows(organizationId), drafts);
        if (diff.isEmpty()) {
            return unsaved(current, diff);
        }
        long version = current + 1;
        List<UUID> createdIds = diff.created().stream().map(draft -> newId.get()).toList();
        if (!diff.created().isEmpty()) {
            dao.insertRows(organizationId, createdIds, diff.created(), userName);
        }
        if (!diff.updated().isEmpty()) {
            dao.updateRows(organizationId, diff.updated().stream().map(change -> change.before().id()).toList(),
                    diff.updated().stream().map(ModelPriceChange::after).toList(), userName);
        }
        if (!diff.deleted().isEmpty()) {
            dao.deleteRows(organizationId, diff.deleted().stream().map(ModelPriceRow::id).toList());
        }
        dao.insertHistory(organizationId, version, historyOf(diff, createdIds), userName);
        dao.updateList(organizationId, version, userName);
        return ModelPriceReplaceResult.builder().version(version).saved(true).diff(diff).warnings(List.of()).build();
    }

    ModelPriceReplaceResult previewReplaceAll(@NonNull Handle handle, @NonNull String organizationId,
            @NonNull List<ModelPriceDraft> drafts, @Nullable Long expectedVersion) {
        var dao = handle.attach(ModelPriceDAO.class);
        long current = dao.findVersion(organizationId).orElse(0L);
        checkExpectedVersion(expectedVersion, current);
        return unsaved(current, ModelPriceDiff.of(dao.findRows(organizationId), drafts));
    }

    private static ModelPriceReplaceResult unsaved(long version, ModelPriceDiff diff) {
        return ModelPriceReplaceResult.builder().version(version).saved(false).diff(diff).warnings(List.of()).build();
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

    private ModelPriceHistoryEntry.ModelPriceHistoryEntryBuilder historyEntry(UUID rowId,
            ModelPriceHistoryAction action) {
        return ModelPriceHistoryEntry.builder().id(newId.get()).rowId(rowId).action(action);
    }
}
