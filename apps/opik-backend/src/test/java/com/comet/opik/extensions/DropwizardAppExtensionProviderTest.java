package com.comet.opik.extensions;

import com.comet.opik.api.resources.utils.ProductionOnlyScan;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class DropwizardAppExtensionProviderTest {

    @RegisterApp
    private final TestDropwizardAppExtension app = mock(TestDropwizardAppExtension.class);

    private final ExtensionContext context = mock(ExtensionContext.class);

    @Test
    void beforeAllWhenTheAppFailsBeforeTheScanEndsRestoresTheContextClassLoader() throws Exception {
        assumeTrue(ProductionOnlyScan.isEnabled(), "the scan includes the test classes");

        var expectedLoader = Thread.currentThread().getContextClassLoader();
        var failure = new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32));
        doAnswer(invocation -> {
            ProductionOnlyScan.hideTestClasses();
            throw failure;
        }).when(app).beforeAll(context);
        var provider = new DropwizardAppExtensionProvider();
        provider.postProcessTestInstance(this, context);

        assertThatThrownBy(() -> provider.beforeAll(context)).isSameAs(failure);

        assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(expectedLoader);
    }
}
