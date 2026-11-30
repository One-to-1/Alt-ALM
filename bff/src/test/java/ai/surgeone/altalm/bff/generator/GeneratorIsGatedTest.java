package ai.surgeone.altalm.bff.generator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The generator's write discipline, enforced on its source rather than hoped for
 * (P4a build plan, decision 2):
 * <ul>
 *   <li>no private HTTP path to ALM — it writes only through the BFF's services;</li>
 *   <li>at most one class (GeneratorWriter, from slice S3) holds those services;</li>
 *   <li>only {@link GeneratorGate} mints a {@link WritePermit}.</li>
 * </ul>
 * Like {@code ApiIsReadOnlyTest}: change it deliberately, never delete it.
 */
class GeneratorIsGatedTest {

    private static final Path ROOT = Path.of("src/main/java/ai/surgeone/altalm/bff/generator");

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(ROOT)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    @Test
    @DisplayName("no HTTP client and no AlmWriteClient anywhere in the generator")
    void noPrivateHttpPath() throws IOException {
        for (Path f : sources()) {
            String src = Files.readString(f);
            assertThat(src).as(f.toString())
                    .doesNotContain("RestClient")
                    .doesNotContain("RestTemplate")
                    .doesNotContain("HttpClient")
                    .doesNotContain("WebClient")
                    .doesNotContain("AlmWriteClient")
                    .doesNotContain("HttpMethod.POST")
                    .doesNotContain("HttpMethod.PUT")
                    .doesNotContain("HttpMethod.DELETE");
        }
    }

    @Test
    @DisplayName("only GeneratorWriter may hold a write-capable service")
    void onlyTheWriterHoldsWriteServices() throws IOException {
        Pattern field = Pattern.compile(
                "(private|protected|public)?\\s*(final\\s+)?(RecordService|LinkService|ParameterService|AttachmentService)\\s+\\w+\\s*[;=]");
        for (Path f : sources()) {
            if (f.getFileName().toString().equals("GeneratorWriter.java")) {
                continue;
            }
            assertThat(field.matcher(Files.readString(f)).find())
                    .as(f + " declares a write-service field; route the write through GeneratorWriter")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("every public GeneratorWriter method takes a WritePermit first (S3)")
    void everyWriterMethodNeedsAPermit() {
        List<java.lang.reflect.Method> methods = java.util.Arrays.stream(GeneratorWriter.class.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers()))
                .toList();
        assertThat(methods).isNotEmpty();
        for (java.lang.reflect.Method m : methods) {
            assertThat(m.getParameterTypes()).as(m.getName())
                    .isNotEmpty()
                    .startsWith(WritePermit.class);
        }
        // And the permit cannot be made from outside the package.
        assertThat(java.util.Arrays.stream(WritePermit.class.getDeclaredConstructors())
                .noneMatch(c -> java.lang.reflect.Modifier.isPublic(c.getModifiers())
                        || java.lang.reflect.Modifier.isProtected(c.getModifiers()))).isTrue();
    }

    @Test
    @DisplayName("only GeneratorGate constructs a WritePermit")
    void onlyTheGateMintsPermits() throws IOException {
        for (Path f : sources()) {
            String name = f.getFileName().toString();
            if (name.equals("GeneratorGate.java") || name.equals("WritePermit.java")) {
                continue;
            }
            assertThat(Files.readString(f)).as(f.toString()).doesNotContain("new WritePermit(");
        }
        assertThat(Files.readString(ROOT.resolve("GeneratorGate.java"))).contains("new WritePermit(");
    }

    @Test
    @DisplayName("only generator.cleanup constructs a DeletionTicket (S4: no bare-delete path)")
    void onlyCleanupMintsTickets() throws IOException {
        for (Path f : sources()) {
            if (f.getParent().getFileName().toString().equals("cleanup")) {
                continue;
            }
            assertThat(Files.readString(f)).as(f.toString()).doesNotContain("new DeletionTicket(");
        }
        assertThat(Files.readString(ROOT.resolve("cleanup/GeneratorCleaner.java"))).contains("new DeletionTicket(");
    }
}
