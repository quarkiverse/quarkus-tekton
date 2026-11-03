package io.quarkiverse.tekton.cli.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.tekton.v1.Task;
import io.quarkiverse.tekton.cli.common.ApplicationProperties;
import io.quarkiverse.tekton.common.utils.Serialization;
import picocli.CommandLine;

class TaskGenerateTest {

    @TempDir
    Path projectRoot;

    StringWriter out = new StringWriter();

    @BeforeEach
    void createProject() throws IOException {
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
    }

    private int execute(String... args) {
        CommandLine commandLine = new CommandLine(new TaskGenerate() {
            @Override
            protected Path getWorkingDirectory() {
                return projectRoot;
            }
        });
        commandLine.setOut(new PrintWriter(out, true));
        commandLine.setErr(new PrintWriter(out, true));
        return commandLine.execute(args);
    }

    @Test
    void rejectsScriptAndCommand() {
        int exitCode = execute("hello", "--image", "ubi", "--script", "echo hello", "--command", "sh,-c");

        assertEquals(CommandLine.ExitCode.USAGE, exitCode);
        assertTrue(out.toString().contains("mutually exclusive"), out.toString());
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
    }

    @Test
    void doesNotWriteAnInvalidTask() {
        int exitCode = execute("Hello", "--image", "ubi", "--script", "echo hello");

        assertNotEquals(CommandLine.ExitCode.OK, exitCode);
        assertTrue(out.toString().contains("Invalid task name: Hello"), out.toString());
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
    }

    @Test
    void doesNotWriteATaskWithoutScriptOrCommand() {
        int exitCode = execute("hello", "--image", "ubi");

        assertNotEquals(CommandLine.ExitCode.OK, exitCode);
        assertTrue(out.toString().contains("needs either a script or a command"), out.toString());
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
    }

    @Test
    void restoresTheApplicationPropertiesWhenTheRegenerationFails() throws IOException {
        Path file = ApplicationProperties.path(projectRoot);
        Files.createDirectories(file.getParent());
        String content = "# My application\nquarkus.tekton.task.hello.image=old\n";
        Files.writeString(file, content);

        // the empty pom.xml is not a buildable project
        int exitCode = execute("hello", "--image", "ubi", "--script", "echo hello");

        assertNotEquals(CommandLine.ExitCode.OK, exitCode);
        assertTrue(out.toString().contains("was restored"), out.toString());
        assertEquals(content, Files.readString(file));
    }

    @Test
    void deletesTheCreatedApplicationPropertiesWhenTheRegenerationFails() {
        int exitCode = execute("hello", "--image", "ubi", "--script", "echo hello");

        assertNotEquals(CommandLine.ExitCode.OK, exitCode);
        assertTrue(out.toString().contains("was restored"), out.toString());
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
    }

    @Test
    void printsTheTaskOnDryRun() {
        int exitCode = execute("list-files", "--image", "quay.io/redhat-cop/ubi8-git:v1.0", "--command", "sh,-c",
                "--args", "ls -la", "--param", "dir=/tmp", "-w", "source::optional", "--dry-run");

        assertEquals(CommandLine.ExitCode.OK, exitCode, out.toString());
        String output = out.toString();
        assertTrue(output.contains("# quarkus.tekton.task.list-files.command=sh,-c"), output);
        assertTrue(output.contains("# quarkus.tekton.task.list-files.args=ls -la"), output);
        assertTrue(output.contains("# quarkus.tekton.task.list-files.param.dir.default=/tmp"), output);
        assertTrue(output.contains("# quarkus.tekton.task.list-files.workspace.source.optional=true"), output);
        // the output is a valid YAML, the properties being comments
        List<HasMetadata> resources = Serialization.unmarshalAsList(output).getItems();
        assertEquals(1, resources.size());
        assertEquals("list-files", resources.get(0).getMetadata().getName());
        assertTrue(resources.get(0) instanceof Task);
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
    }

    @Test
    void writesOnlyTheTaskYamlToTheOutputFile() throws IOException {
        // no project is needed, as the application.properties is not written and the resources are not regenerated
        Files.delete(projectRoot.resolve("pom.xml"));

        int exitCode = execute("hello", "--image", "ubi", "--script", "echo hello", "--output", "tasks/hello.yaml");

        assertEquals(CommandLine.ExitCode.OK, exitCode, out.toString());
        Path file = projectRoot.resolve("tasks/hello.yaml");
        assertTrue(out.toString().contains("kubectl apply -f " + file), out.toString());
        List<HasMetadata> resources = Serialization.unmarshalAsList(Files.readString(file)).getItems();
        assertEquals(1, resources.size());
        assertEquals("hello", resources.get(0).getMetadata().getName());
        assertFalse(Files.exists(ApplicationProperties.path(projectRoot)));
        assertFalse(Files.exists(projectRoot.resolve(".tekton")));
    }

    @Test
    void doesNotWriteTheOutputFileOfAnInvalidTask() {
        int exitCode = execute("Hello", "--image", "ubi", "--script", "echo hello", "-o", "hello.yaml");

        assertNotEquals(CommandLine.ExitCode.OK, exitCode);
        assertFalse(Files.exists(projectRoot.resolve("hello.yaml")));
    }

    @Test
    void rejectsDryRunAndOutput() {
        int exitCode = execute("hello", "--image", "ubi", "--script", "echo hello", "--dry-run", "-o", "hello.yaml");

        assertEquals(CommandLine.ExitCode.USAGE, exitCode);
        assertTrue(out.toString().contains("mutually exclusive"), out.toString());
        assertFalse(Files.exists(projectRoot.resolve("hello.yaml")));
    }
}
