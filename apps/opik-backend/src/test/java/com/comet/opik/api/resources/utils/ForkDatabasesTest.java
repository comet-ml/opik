package com.comet.opik.api.resources.utils;

import org.junit.jupiter.api.Test;

import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ForkDatabasesTest {

    private static final Pattern GRANT = Pattern.compile("GRANT SELECT ON (\\w+)\\.(\\w+)<");

    @Test
    void readOnlyUsersConfigGrantsEveryTableAndRowPolicyOnTheDatabaseOfEachFork() throws Exception {
        String config = ForkDatabases.readOnlyUsersConfig();

        var document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)));
        var baseGrants = GRANT.matcher(config).results()
                .filter(grant -> grant.group(1).equals(ForkDatabases.BASE_NAME))
                .map(grant -> grant.group(2))
                .toList();
        var basePolicies = document.getElementsByTagName(ForkDatabases.BASE_NAME);

        assertThat(baseGrants).isNotEmpty();
        assertThat(basePolicies.getLength()).isPositive();
        IntStream.rangeClosed(1, 8).mapToObj(fork -> ForkDatabases.BASE_NAME + "_" + fork).forEach(database -> {
            var forkGrants = GRANT.matcher(config).results()
                    .filter(grant -> grant.group(1).equals(database))
                    .map(grant -> grant.group(2))
                    .toList();
            assertThat(forkGrants).as(database).isEqualTo(baseGrants);
            assertThat(document.getElementsByTagName(database).getLength()).as(database)
                    .isEqualTo(basePolicies.getLength());
        });
        assertThat(GRANT.matcher(config).results().count()).isEqualTo(9L * baseGrants.size());
    }
}
