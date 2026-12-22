package org.jboss.pnc.gradlemanipulator.manipulation.actions;

import static org.apache.commons.lang3.StringUtils.isNotEmpty;

import java.util.ArrayList;
import java.util.List;
import org.gradle.api.Action;
import org.gradle.api.Project;
import org.gradle.api.logging.Logger;
import org.gradle.api.tasks.javadoc.Javadoc;
import org.gradle.external.javadoc.MinimalJavadocOptions;
import org.gradle.external.javadoc.StandardJavadocDocletOptions;
import org.jboss.pnc.gradlemanipulator.common.logging.GMLogger;

/**
 * Injects HTTP/HTTPS proxy system properties as {@code jFlags} on every Javadoc task so
 * that the forked {@code javadoc} JVM can reach external URLs through the proxy.
 *
 * <p>
 * The {@code javadoc} tool runs in a child JVM and does not inherit the parent JVM's
 * proxy system properties automatically (see
 * <a href="https://issues.gradle.org/browse/GRADLE-1228">GRADLE-1228</a>). This action
 * forwards every non-blank proxy property as a {@code -D} flag, which is the standard way
 * to pass JVM arguments to the {@code javadoc} tool.
 *
 * <p>
 * Forwarding the host and port lets {@code javadoc} reach an authenticating proxy but not
 * authenticate to it: the JDK ignores {@code http.proxyUser}/{@code http.proxyPassword} and the
 * child JVM has no {@code Authenticator}, so fetching an external {@code -link} URL fails with
 * {@code 407 Proxy Authentication Required}. A failed {@code -link} produces the same output as
 * no {@code -link} but makes {@code javadoc} exit non-zero. Therefore, when a proxy host is
 * configured, external {@code http(s)} entries are also removed from
 * {@link StandardJavadocDocletOptions#getLinks()}. {@code linksOffline} is not touched as it
 * does not fetch anything.
 *
 * <p>
 * Compatible with Gradle 4.10 – 9.x and with both Groovy and Kotlin DSL projects.
 * No reflection is required: {@link Javadoc}, {@link MinimalJavadocOptions} and
 * {@link StandardJavadocDocletOptions} have been stable across the full version range.
 */
public class JavadocProxyFlagsAction implements Action<Project> {

    /**
     * The proxy-related system property names to forward, in declaration order.
     * Each property is only forwarded when it is non-blank at the time of configuration.
     */
    private static final String[] PROXY_PROPERTIES = {
            "http.proxyHost",
            "http.proxyPort",
            "https.proxyHost",
            "https.proxyPort",
            "http.nonProxyHosts",
            "https.nonProxyHosts",
    };

    private final Logger logger = GMLogger.getLogger(getClass());

    /**
     * Applies proxy {@code jFlags} to all {@link Javadoc} tasks in the given project and removes
     * external {@code http(s)} links from them (see the class documentation).
     * Tasks that have already had a given flag set are skipped for that flag, making this
     * action idempotent across repeated {@code afterEvaluate} calls.
     *
     * @param project the project whose Javadoc tasks are to be configured
     */
    @Override
    public void execute(Project project) {
        List<String> flags = new ArrayList<>();
        for (String key : PROXY_PROPERTIES) {
            String value = System.getProperty(key);
            if (isNotEmpty(value)) {
                flags.add("-D" + key + "=" + value);
            }
        }

        if (flags.isEmpty()) {
            logger.debug(
                    "No proxy system properties found; skipping Javadoc jFlags injection for project '{}'",
                    project.getName());
            return;
        }

        final boolean proxyConfigured = isNotEmpty(System.getProperty("http.proxyHost"))
                || isNotEmpty(System.getProperty("https.proxyHost"));

        // withType(Javadoc.class).configureEach(…) is the lazy API (Gradle 4.9+).
        // It handles zero, one, or many Javadoc tasks without throwing when none exist.
        project.getTasks().withType(Javadoc.class).configureEach(task -> {
            MinimalJavadocOptions options = task.getOptions();
            List<String> existing = options.getJFlags();
            List<String> toAdd = new ArrayList<>();
            for (String flag : flags) {
                if (existing == null || !existing.contains(flag)) {
                    toAdd.add(flag);
                    logger.info(
                            "Javadoc task '{}' in project '{}': adding proxy jFlag '{}'",
                            task.getName(),
                            project.getName(),
                            flag);
                }
            }
            if (!toAdd.isEmpty()) {
                options.jFlags(toAdd.toArray(new String[0]));
            }

            if (proxyConfigured && options instanceof StandardJavadocDocletOptions) {
                removeExternalLinks(project, task, (StandardJavadocDocletOptions) options);
            }
        });
    }

    private void removeExternalLinks(Project project, Javadoc task, StandardJavadocDocletOptions options) {
        List<String> links = options.getLinks();
        if (links == null || links.isEmpty()) {
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String link : links) {
            if (isExternal(link)) {
                logger.info(
                        "Javadoc task '{}' in project '{}': removing external link '{}' as the proxy "
                                + "cannot be authenticated to by javadoc",
                        task.getName(),
                        project.getName(),
                        link);
            } else {
                kept.add(link);
            }
        }
        if (kept.size() != links.size()) {
            options.setLinks(kept);
        }
    }

    private static boolean isExternal(String link) {
        return link != null && (link.startsWith("http://") || link.startsWith("https://"));
    }
}
