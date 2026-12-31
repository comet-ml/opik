package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import org.junit.jupiter.api.extension.ExtendWith;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.List;

/** Only the deprecated flag is set, so s3-compatible and proxy are derived from it. */
@ExtendWith(DropwizardAppExtensionProvider.class)
class AttachmentResourceMinIOTest extends AttachmentResourceProxyTransferTestBase {

    @RegisterApp
    private final TestDropwizardAppExtension APP = newApp(true, List.of());
}
