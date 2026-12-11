package com.comet.opik.api.resources.utils;

import com.comet.opik.OpikApplication;
import lombok.experimental.UtilityClass;

import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;

/**
 * Keeps the application's classpath scan ({@code enableAutoConfig()}) on the production classes in tests.
 * <p>
 * The scan asks the thread's context class loader for every root that holds the application package, then loads and
 * initialises every class under them. On the test classpath that includes the test classes, so their static
 * initialisers run on the first application start of each JVM. Until guicey has initialised, the context class loader
 * shows the scan only the root that holds {@link OpikApplication}, and delegates everything else.
 * <p>
 * So the scan does not find extensions declared in test classes: a test registers them with
 * {@code AppContextConfig.extensions(...)}.
 * <p>
 * A thread created while the test classes are hidden inherits that context class loader and keeps it.
 * {@code IsAliveE2ETest} checks that the application starts no such thread, but only for the modules it boots.
 */
@UtilityClass
public class ProductionOnlyScan {

    private static final String SCANNED_PATH = OpikApplication.class.getPackageName().replace('.', '/');

    private static final String PRODUCTION_ROOT = OpikApplication.class.getProtectionDomain().getCodeSource()
            .getLocation().toString();

    private static final ThreadLocal<ClassLoader> PREVIOUS = new ThreadLocal<>();

    public static boolean isHidingTestClasses(ClassLoader loader) {
        return loader instanceof ProductionRootLoader;
    }

    /**
     * Must run before the application scans, on the thread that starts it. Pair it with {@link #restore()}.
     */
    public static void hideTestClasses() {
        if (PREVIOUS.get() != null) {
            return;
        }
        var thread = Thread.currentThread();
        PREVIOUS.set(thread.getContextClassLoader());
        thread.setContextClassLoader(new ProductionRootLoader(thread.getContextClassLoader()));
    }

    /**
     * Puts back the context class loader of the calling thread. Does nothing when it is already back.
     */
    public static void restore() {
        var previous = PREVIOUS.get();
        if (previous != null) {
            Thread.currentThread().setContextClassLoader(previous);
            PREVIOUS.remove();
        }
    }

    private static final class ProductionRootLoader extends ClassLoader {

        private ProductionRootLoader(ClassLoader parent) {
            super(parent);
        }

        // Only this method is filtered, on purpose: the scan lists its roots with it. getResource and
        // getResourceAsStream still see the test classpath.
        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            var resources = getParent().getResources(name);
            if (!name.startsWith(SCANNED_PATH)) {
                return resources;
            }
            return Collections.enumeration(Collections.list(resources).stream()
                    .filter(url -> url.toString().startsWith(PRODUCTION_ROOT)
                            || url.toString().startsWith("jar:" + PRODUCTION_ROOT))
                    .toList());
        }
    }
}
