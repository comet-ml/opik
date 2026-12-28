package com.comet.opik.api.resources.utils;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ForkDatabasesTest {

    private static final Pattern GRANT = Pattern.compile("GRANT SELECT(?:\\([^)]*\\))? ON (\\w+)\\.(\\w+)<");

    @Test
    void readOnlyUsersConfigGrantsEveryTableAndRowPolicyOnTheDatabaseOfEachFork() throws Exception {
        String config = ForkDatabases.readOnlyUsersConfig();

        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)));
        var baseGrants = grants(config, ForkDatabases.BASE_NAME);
        var basePolicies = policies(document, ForkDatabases.BASE_NAME);

        assertThat(baseGrants).isNotEmpty();
        assertThat(basePolicies).isNotEmpty();
        IntStream.rangeClosed(1, ForkDatabases.MAX_FORKS).mapToObj(ForkDatabases::databaseName).forEach(database -> {
            assertThat(grants(config, database)).as(database).isEqualTo(baseGrants);
            assertThat(policies(document, database)).as(database).isEqualTo(basePolicies);
        });
        assertThat(GRANT.matcher(config).results().count())
                .isEqualTo((ForkDatabases.MAX_FORKS + 1L) * baseGrants.size());
    }

    private static List<String> grants(String config, String database) {
        return GRANT.matcher(config).results()
                .filter(grant -> grant.group(1).equals(database))
                .map(grant -> grant.group(2))
                .toList();
    }

    /** Each table of each row policy block of {@code database}, with its filter. */
    private static List<String> policies(Document document, String database) {
        var policies = new ArrayList<String>();
        var blocks = document.getElementsByTagName(database);
        for (int i = 0; i < blocks.getLength(); i++) {
            var tables = blocks.item(i).getChildNodes();
            for (int j = 0; j < tables.getLength(); j++) {
                if (tables.item(j) instanceof Element table) {
                    policies.add("%d %s %s".formatted(i, table.getTagName(), table.getTextContent().strip()));
                }
            }
        }
        return policies;
    }
}
