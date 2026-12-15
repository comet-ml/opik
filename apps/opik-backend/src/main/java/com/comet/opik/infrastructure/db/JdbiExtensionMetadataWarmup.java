package com.comet.opik.infrastructure.db;

import com.google.common.reflect.ClassPath;
import io.dropwizard.lifecycle.Managed;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.config.ConfigRegistry;
import org.jdbi.v3.core.extension.ExtensionContext;
import org.jdbi.v3.core.extension.Extensions;
import org.jdbi.v3.core.extension.HandleSupplier;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

import java.io.IOException;
import java.util.concurrent.Callable;

/**
 * Builds the JDBI extension metadata of every DAO once, at start-up, in the root configuration.
 *
 * <p>Each handle copies the root configuration, including the cache of extension metadata. Metadata built while a
 * handle attaches a DAO lands in that handle's copy and is dropped when the handle closes, so every transaction
 * built it again for each DAO it attached. Built in the root configuration, it is copied into every handle instead.
 *
 * <p>The metadata is built the way attaching a DAO builds it, from the configuration it is attached in: here the
 * root one, which every handle's is a copy of. Nothing else of the root configuration changes, and a DAO this
 * misses is still built per handle, as before.
 */
@Slf4j
@EagerSingleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class JdbiExtensionMetadataWarmup implements Managed {

    private static final String APPLICATION_PACKAGE = "com.comet.opik";

    private final @NonNull Jdbi jdbi;

    @Override
    public void start() {
        var extensions = jdbi.getConfig(Extensions.class);
        var supplier = new RootConfigurationSupplier(jdbi);
        int warmed = 0;
        try {
            var loader = getClass().getClassLoader();
            for (var classInfo : ClassPath.from(loader).getTopLevelClassesRecursive(APPLICATION_PACKAGE)) {
                warmed += warm(extensions, supplier, classInfo.getName(), loader) ? 1 : 0;
            }
        } catch (IOException | RuntimeException exception) {
            log.warn("Could not build the JDBI extension metadata at start-up, each handle builds it, warmed '{}'",
                    warmed, exception);
            return;
        }
        log.info("Built the JDBI extension metadata at start-up, extensions '{}'", warmed);
    }

    private static boolean warm(Extensions extensions, HandleSupplier supplier, String className,
            ClassLoader loader) {
        Class<?> type;
        try {
            // Loaded without initializing it: only its methods and annotations are read.
            type = Class.forName(className, false, loader);
        } catch (ClassNotFoundException | LinkageError exception) {
            return false;
        }
        if (!type.isInterface() || !extensions.hasExtensionFor(type)) {
            return false;
        }
        try {
            return extensions.findFor(type, supplier).isPresent();
        } catch (RuntimeException exception) {
            log.warn("Could not build the JDBI extension metadata, extension '{}'", className, exception);
            return false;
        }
    }

    /**
     * Gives the extension factory the root configuration to build the metadata in. Attaching only builds the proxy,
     * so no statement runs and no handle is opened.
     */
    @RequiredArgsConstructor
    private static class RootConfigurationSupplier implements HandleSupplier {

        private final Jdbi jdbi;

        @Override
        public Handle getHandle() {
            throw new UnsupportedOperationException("Building extension metadata opens no handle");
        }

        @Override
        public Jdbi getJdbi() {
            return jdbi;
        }

        @Override
        public ConfigRegistry getConfig() {
            return jdbi.getConfig();
        }

        @Override
        public <V> V invokeInContext(ExtensionContext extensionContext, Callable<V> task) {
            throw new UnsupportedOperationException("Building extension metadata invokes no extension");
        }
    }
}
