package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import org.junit.jupiter.api.extension.ExtendWith;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.List;

/** The explicit settings win over the deprecated flag, which on its own means aws and direct. */
@ExtendWith(DropwizardAppExtensionProvider.class)
class AttachmentResourceProxyTransferTest extends AttachmentResourceProxyTransferTestBase {

    @RegisterApp
    private final TestDropwizardAppExtension APP = newApp(false, List.of(
            CustomConfig.builder().key("s3Config.objectStorageProvider").value("s3-compatible").build(),
            CustomConfig.builder().key("s3Config.objectStorageTransferMode").value("proxy").build()));
}
