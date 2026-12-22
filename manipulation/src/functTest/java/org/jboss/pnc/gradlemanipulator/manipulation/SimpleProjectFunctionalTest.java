package org.jboss.pnc.gradlemanipulator.manipulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.jar.JarInputStream;
import java.util.jar.Manifest;
import org.apache.maven.model.Model;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;
import org.gradle.internal.Pair;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.gradle.testkit.runner.UnexpectedBuildFailure;
import org.gradle.util.GradleVersion;
import org.jboss.pnc.gradlemanipulator.common.io.ManipulationIO;
import org.jboss.pnc.gradlemanipulator.common.model.ManipulationModel;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestRule;
import uk.org.webcompere.systemstubs.rules.SystemOutRule;
import uk.org.webcompere.systemstubs.rules.SystemPropertiesRule;

public class SimpleProjectFunctionalTest {

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();

    @Rule
    public final SystemOutRule systemOutRule = new SystemOutRule();

    @Rule
    public final TestRule restoreSystemProperties = new SystemPropertiesRule();

    @Test
    public void ignoreMissingManipulationFile() throws IOException, URISyntaxException {
        // XXX: NCL-6050: Could not get unknown property 'generatePomFileForPluginMavenPublication' for
        // project ':build-tools' of type org.gradle.api.Project only available from Gradle 5.0
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();
        Files.delete(Paths.get(simpleProjectRoot.toString(), ManipulationIO.MANIPULATION_FILE_NAME));

        TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("generatePomFileForMainPublication")
                .forwardOutput()
                .withPluginClasspath()
                .build();

        assertTrue(systemOutRule.getLinesNormalized().contains("No manipulation.json found in"));
    }

    @Test
    public void testDisableGME() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("-Dmanipulation.disable=true", "generatePomFileForMainPublication")
                .build();

        assertTrue(systemOutRule.getLinesNormalized().contains("Gradle Manipulator disabled"));
    }

    @Test
    public void ensureProperPomGenerated() throws IOException, URISyntaxException, XmlPullParserException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        final ManipulationModel alignment = ManipulationIO.readManipulationModel(simpleProjectRoot);

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "generatePomFileForMainPublication")
                .build();

        assertThat(buildResult.task(":" + "generatePomFileForMainPublication").getOutcome())
                .isEqualTo(TaskOutcome.SUCCESS);
        final Pair<Model, ManipulationModel> modelAndModule = TestUtils.getModelAndCheckGAV(
                simpleProjectRoot,
                alignment,
                "build/publications/main/pom-default.xml");

        final ManipulationModel module = modelAndModule.getRight();
        assertThat(modelAndModule.getLeft().getDependencies())
                .extracting("artifactId", "version")
                .containsOnly(
                        TestUtils.getAlignedTuple(module, "hibernate-core"),
                        TestUtils.getAlignedTuple(module, "commons-lang3", "3.8.1"),
                        TestUtils.getAlignedTuple(module, "undertow-core"));
    }

    @Test
    public void ensureDocs() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("distZip")
                .forwardOutput()
                .withPluginClasspath()
                .build();

        assertThat(buildResult.task(":" + "distZip").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(simpleProjectRoot.toPath().resolve("build/distributions/dummy-1.0.1-redhat-00001-docs.zip"))
                .exists();
        assertThat(simpleProjectRoot.toPath().resolve("build/distributions/dummy-1.0.1-redhat-00001-dist.zip"))
                .exists();
    }

    @Test
    public void ensurePublish() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        final File publishDirectory = tempDir.newFolder("publish");
        System.setProperty("AProxDeployUrl", "file://" + publishDirectory.toString());

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "publish")
                .forwardOutput()
                .withPluginClasspath()
                .build();

        final String ARTIFACT_VERSION = "1.0.1-redhat-00001";
        final Path PATH_IN_REPOSITORY = Paths.get("org/acme/root/" + ARTIFACT_VERSION);
        final File repoPathToJar = publishDirectory.toPath()
                .resolve(PATH_IN_REPOSITORY)
                .resolve("root-" + ARTIFACT_VERSION + ".jar")
                .toFile();

        try (JarInputStream jarStream = new JarInputStream(Files.newInputStream(repoPathToJar.toPath()))) {
            final Manifest manifest = jarStream.getManifest();
            assertThat(manifest.getMainAttributes().getValue("Implementation-Version")).contains(ARTIFACT_VERSION);
        }

        assertThat(buildResult.task(":" + "publishMainPublicationToJboss-snapshots-repositoryRepository").getOutcome())
                .isEqualTo(TaskOutcome.SKIPPED);
        assertThat(buildResult.task(":" + "publish").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(publishDirectory).exists();
        assertTrue(
                systemOutRule.getLinesNormalized()
                        .contains("as buildSrc is build-time only and not configured for publishing"));
    }

    @Test
    public void enforceDeployPluginThatWasAlreadyConfigured() throws Exception {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        final File publishDirectory = tempDir.newFolder("publish");
        System.setProperty("AProxDeployUrl", "file://" + publishDirectory.toString());

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "publish", "-DdeployPlugin=maven-publish")
                .forwardOutput()
                .withPluginClasspath()
                .build();

        assertThat(buildResult.task(":" + "publish").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
    }

    @Test(expected = UnexpectedBuildFailure.class)
    public void enforceDifferentDeployPluginThanConfigured() throws Exception {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        final File publishDirectory = tempDir.newFolder("publish");
        System.setProperty("AProxDeployUrl", "file://" + publishDirectory.toString());

        TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "publish", "-DdeployPlugin=maven")
                .forwardOutput()
                .withPluginClasspath()
                .build();
    }

    @Test
    public void ensureJavadocProxyFlagsInjected() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        // TestUtils.createGradleRunner() forwards all non-built-in system properties as -D JVM
        // args to the forked daemon, so the JavadocProxyFlagsAction running inside the build
        // will see these values via System.getProperty(key).
        System.setProperty("http.proxyHost", "proxy.example.test");
        System.setProperty("http.proxyPort", "8080");

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "api")
                .build();

        assertThat(buildResult.task(":api").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(buildResult.getOutput())
                .contains("adding proxy jFlag '-Dhttp.proxyHost=proxy.example.test'");
        assertThat(buildResult.getOutput())
                .contains("adding proxy jFlag '-Dhttp.proxyPort=8080'");
    }

    @Test
    public void ensureJavadocExternalLinksRemovedWhenProxyConfigured() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        final Path buildFile = simpleProjectRoot.toPath().resolve("build.gradle");
        assertThat(buildFile).exists();
        // An unreachable external link would make javadoc fail (non-zero exit) if it were fetched.
        // linksOffline does not fetch anything, so it must be left alone.
        Files.write(
                buildFile,
                ("\napi { options.links 'https://docs.example.invalid/api/'\n"
                        + "options.linksOffline 'https://offline.example.invalid/api/', '"
                        + simpleProjectRoot.getAbsolutePath().replace("\\", "/")
                        + "/offline-docs' }\n").getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND);
        final Path offlineDocs = Files.createDirectories(simpleProjectRoot.toPath().resolve("offline-docs"));
        Files.write(offlineDocs.resolve("package-list"), "org.acme\n".getBytes(StandardCharsets.UTF_8));

        System.setProperty("http.proxyHost", "proxy.example.test");
        System.setProperty("http.proxyPort", "8080");

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "api")
                .build();

        assertThat(buildResult.task(":api").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(buildResult.getOutput())
                .contains("removing external link 'https://docs.example.invalid/api/'");
        assertThat(buildResult.getOutput()).doesNotContain("offline.example.invalid' as the proxy");
        assertThat(buildResult.getOutput()).doesNotContain("Error fetching URL");
    }

    @Test
    public void ensureJavadocExternalLinksKeptWithoutProxy() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        final Path buildFile = simpleProjectRoot.toPath().resolve("build.gradle");
        // Only checks that nothing is removed: the link is added to a task that is not executed.
        Files.write(
                buildFile,
                ("\napi { options.links 'https://docs.example.invalid/api/' }\n"
                        + "task printLinks { doLast { println 'LINKS=' + api.options.links } }\n")
                        .getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND);

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "printLinks")
                .build();

        assertThat(buildResult.getOutput()).contains("LINKS=[https://docs.example.invalid/api/]");
        assertThat(buildResult.getOutput()).doesNotContain("removing external link");
    }

    @Test
    public void ensureJavadocProxyFlagsDisabledByProperty() throws IOException, URISyntaxException {
        assumeTrue(GradleVersion.current().compareTo(GradleVersion.version("5.0")) >= 0);

        final File simpleProjectRoot = tempDir.newFolder("simple-project");
        TestUtils.copyDirectory("simple-project", simpleProjectRoot);
        assertThat(simpleProjectRoot.toPath().resolve("build.gradle")).exists();

        System.setProperty("http.proxyHost", "proxy.example.test");

        final BuildResult buildResult = TestUtils.createGradleRunner()
                .withProjectDir(simpleProjectRoot)
                .withArguments("--info", "api", "-DjavadocProxyFlags=false")
                .build();

        assertThat(buildResult.task(":api").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(buildResult.getOutput()).doesNotContain("adding proxy jFlag");
    }
}
