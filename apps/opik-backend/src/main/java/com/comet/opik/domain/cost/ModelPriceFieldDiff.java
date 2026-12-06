package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What replacing an organization's priced fields with a requested list changes, matched by usage key. */
@Builder(toBuilder = true)
public record ModelPriceFieldDiff(
        @NonNull List<ModelPriceField> created,
        @NonNull List<FieldChange> updated,
        @NonNull List<ModelPriceFieldRow> deleted,
        @NonNull List<ModelPriceFieldRow> unchanged) {

    public static final ModelPriceFieldDiff NONE = ModelPriceFieldDiff.builder()
            .created(List.of())
            .updated(List.of())
            .deleted(List.of())
            .unchanged(List.of())
            .build();

    @Builder(toBuilder = true)
    public record FieldChange(@NonNull ModelPriceFieldRow before, @NonNull ModelPriceField after) {
    }

    static ModelPriceFieldDiff of(@NonNull List<ModelPriceFieldRow> stored, @NonNull List<ModelPriceField> requested) {
        Map<String, ModelPriceFieldRow> storedByKey = new LinkedHashMap<>();
        stored.forEach(row -> storedByKey.put(row.field().fieldKey(), row));
        var created = new ArrayList<ModelPriceField>();
        var updated = new ArrayList<FieldChange>();
        var unchanged = new ArrayList<ModelPriceFieldRow>();
        for (ModelPriceField field : requested) {
            ModelPriceFieldRow existing = storedByKey.remove(field.fieldKey());
            if (existing == null) {
                created.add(field);
            } else if (existing.field().equals(field)) {
                unchanged.add(existing);
            } else {
                updated.add(FieldChange.builder().before(existing).after(field).build());
            }
        }
        return ModelPriceFieldDiff.builder()
                .created(List.copyOf(created))
                .updated(List.copyOf(updated))
                .deleted(List.copyOf(storedByKey.values()))
                .unchanged(List.copyOf(unchanged))
                .build();
    }

    public boolean isEmpty() {
        return created.isEmpty() && updated.isEmpty() && deleted.isEmpty();
    }
}
