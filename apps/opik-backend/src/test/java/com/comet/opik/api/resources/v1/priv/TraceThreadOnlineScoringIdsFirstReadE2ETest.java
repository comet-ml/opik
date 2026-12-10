package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.extensions.RegisterApp;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.List;

/** The same scenarios with the thread judge reading trace ids first and bodies only up to the routing threshold. */
class TraceThreadOnlineScoringIdsFirstReadE2ETest extends TraceThreadOnlineScoringAgenticToolsE2ETest {

    // The app extension looks up @RegisterApp on the test class itself, not its superclasses.
    @RegisterApp
    private final TestDropwizardAppExtension idsFirstApp = app;

    @Override
    List<CustomConfig> customConfigs() {
        return List.of(new CustomConfig("onlineScoring.threadIdsFirstRead", "true"),
                new CustomConfig("onlineScoring.threadIdsFirstReadChunkSize", "100"));
    }
}
