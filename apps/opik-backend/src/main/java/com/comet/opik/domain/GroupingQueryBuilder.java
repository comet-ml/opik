package com.comet.opik.domain;

import com.comet.opik.api.filter.FieldType;
import com.comet.opik.api.grouping.GroupBy;
import com.comet.opik.domain.filter.JsonPathUtils;
import io.r2dbc.spi.Statement;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.stringtemplate.v4.ST;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Singleton
@Slf4j
public class GroupingQueryBuilder {

    /**
     * Regex pattern for validating JSON path keys.
     *
     * Validates JSON paths that:
     * - Start with '$'
     * - May be followed by:
     *   - Dot notation for object keys (e.g., .key, .key_name)
     *   - Array indices (e.g., [0], [123])
     *   - Bracket notation for string keys (e.g., ['key'], ['complex.key'])
     * - Allows multiple segments (e.g., $.key[0]['another_key'], $.key1.key2)
     *
     * Examples of valid paths:
     *   $, $.key, $['key'], $[0], $[4].model, $.key[0]['another_key'], $.key1.key2, $.input.key[4].role, $.input['key1'][12]['key2']
     *
     * Examples of invalid paths:
     *   $[0].['model weird'], $.key with space, $[abc], $['unterminated], model.xx, $.
     *
     */
    private static final String VALID_JSON_KEY_REGEXP = "^\\$(?:\\.(?:[A-Za-z0-9_]+)|\\[\\d+\\]|\\['(?:[^'\\\\]|\\\\.)*'\\])*$";
    public static final String DUMMY_JSON_KEY = "$.__dummy__";

    public void addGroupingTemplateParams(@NonNull List<GroupBy> groups, @NonNull ST template) {
        List<String> groupings = IntStream.range(0, groups.size())
                .mapToObj(i -> toGroupingExpression(groups.get(i), i))
                .toList();

        String groupByClause = String.join(", ", groupings);
        String groupBySelect = IntStream.range(0, groups.size())
                .mapToObj(i -> "%s AS group_%d".formatted(groupings.get(i), i))
                .collect(Collectors.joining(", "));

        template.add("groupBy", groupByClause);
        template.add("groupSelects", groupBySelect);
    }

    // The dictionary key is passed as a bind parameter, the same way the filter and sorting builders do it.
    // The placeholder index matches the group's position, so it lines up with the group_<i> alias and with the
    // bind loop in bindGroupingKeys.
    private static String toGroupingExpression(GroupBy group, int index) {
        return switch (group.type()) {
            case DICTIONARY -> "JSON_VALUE(%s, :group_key_%s)".formatted(group.field(), index);
            case STRING -> group.field();
            case LIST -> "arrayJoin(if(empty(%s), [''], %s))".formatted(group.field(), group.field());
            default -> throw new BadRequestException("Unsupported grouping field type: " + group.type());
        };
    }

    /**
     * Binds the dictionary grouping keys for the placeholders emitted by
     * {@link #addGroupingTemplateParams(List, ST)}. Iterates the same groups in the same order, so each
     * {@code :group_key_<i>} is bound to the validated key for the group at that index.
     */
    public static void bindGroupingKeys(@NonNull Statement statement, @NonNull List<GroupBy> groups) {
        IntStream.range(0, groups.size())
                .filter(i -> groups.get(i).type() == FieldType.DICTIONARY)
                .forEach(i -> statement.bind("group_key_" + i, getKeyAndValidate(groups.get(i))));
    }

    private static String getKeyAndValidate(GroupBy group) {
        String key = JsonPathUtils.toRootedJsonPath(group.key());
        return isValidJsonPath(key) ? key : DUMMY_JSON_KEY;
    }

    static boolean isValidJsonPath(String path) {
        // must start with "$" and match allowed patterns
        return path.matches(VALID_JSON_KEY_REGEXP);
    }
}
