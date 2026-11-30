package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.Refusal;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Run manifests on disk: one {@code <runId>.jsonl} per run under
 * {@code alt-alm.generator.manifest-dir} (git-ignored, {@code generator-runs/}).
 *
 * <p><strong>A torn last line is tolerated, and cut off.</strong> A crash during an append can leave
 * a partial line with no terminating newline. It is never meaningful — an append returns only after
 * the newline is on disk, and the executor sends nothing until then — so reading ignores it, and
 * opening for append truncates it first. Otherwise the next line would be glued onto the fragment and
 * both would be lost. A newline-terminated line that does not parse is real corruption and is
 * refused loudly.
 *
 * <p>⚠️ fsync on a OneDrive-synced folder may be slow or locked (build plan S3, risks). On a dev
 * machine whose repo lives under OneDrive, point {@code manifest-dir} outside it.
 */
@Component
public class ManifestStore {

    /** Run ids become file names, so they are held to a character set with no path in it. */
    private static final Pattern RUN_ID = Pattern.compile("^[A-Za-z0-9-]{1,64}$");
    private static final String SUFFIX = ".jsonl";

    private final Path directory;

    public ManifestStore(GeneratorProperties props) {
        this.directory = props.getManifestDir();
    }

    /**
     * Creates a run's manifest and writes its header durably.
     *
     * @throws GeneratorRefusedException RUN_EXISTS when the run already has one — a run id is never
     *                                   reused, because cleanup trusts a manifest to describe exactly
     *                                   one run
     */
    public Manifest create(ManifestLine.Header header) {
        Path file = fileFor(header.runId());
        FileChannel channel;
        try {
            Files.createDirectories(directory);
            channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
        } catch (FileAlreadyExistsException e) {
            throw new GeneratorRefusedException(Refusal.Code.RUN_EXISTS,
                    "run " + header.runId() + " already has a manifest — preview again for a new run id");
        } catch (IOException e) {
            throw new UncheckedIOException("could not create the run manifest", e);
        }
        Manifest manifest = new Manifest(file, channel, List.of());
        try {
            manifest.append(header);
        } catch (RuntimeException e) {
            manifest.close();
            throw e;
        }
        return manifest;
    }

    /**
     * Opens a run's manifest for reading and appending, cutting off a torn last line.
     *
     * @return empty when the run has no manifest
     * @throws IllegalStateException when the file is corrupt or has no header
     */
    public Optional<Manifest> open(String runId) {
        Path file = fileFor(runId);
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("could not read the run manifest", e);
        }
        Parsed parsed = parse(bytes, file);
        try {
            if (parsed.durableLength() < bytes.length) {
                try (FileChannel trim = FileChannel.open(file, StandardOpenOption.WRITE)) {
                    trim.truncate(parsed.durableLength());
                    trim.force(true);
                }
            }
            FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            return Optional.of(new Manifest(file, channel, parsed.lines()));
        } catch (IOException e) {
            throw new UncheckedIOException("could not open the run manifest for appending", e);
        }
    }

    /**
     * A run's durable lines, read without opening the file for writing — no truncation, no channel.
     * For status reads, which may race another thread's append: {@link #open} would cut off what
     * looks like a torn last line but is a line still being written. A partial line is ignored here,
     * exactly as {@link #open} ignores it, just without touching the file.
     *
     * @return empty when the run has no manifest; the returned manifest refuses appends
     */
    public Optional<Manifest> snapshot(String runId) {
        Path file = fileFor(runId);
        try {
            return Optional.of(new Manifest(file, null, parse(Files.readAllBytes(file), file).lines()));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("could not read the run manifest", e);
        }
    }

    /**
     * Opens a run's manifest <em>for this project</em> — the first step of a resume or a cleanup,
     * and purely local: it makes no ALM call, so a mismatch is refused before any read.
     *
     * @throws GeneratorRefusedException PLAN_INVALID when the run has no manifest; PROJECT_MISMATCH
     *                                   when its header names a different project's pseudonym
     */
    public Manifest openFor(AlmProjectRef project, String runId) {
        Manifest manifest = open(runId).orElseThrow(() -> new GeneratorRefusedException(
                Refusal.Code.PLAN_INVALID, "run " + runId + " has no manifest"));
        String recorded = manifest.header().projectPseudonym();
        if (project == null || !recorded.equals(project.pseudonym())) {
            manifest.close();
            throw new GeneratorRefusedException(Refusal.Code.PROJECT_MISMATCH,
                    "run " + runId + " was made in " + recorded + ", not in "
                            + (project == null ? "no project" : project.pseudonym()));
        }
        return manifest;
    }

    /** Every readable run's header, newest file name last. Unreadable files are skipped. */
    public List<ManifestLine.Header> list() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<ManifestLine.Header> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(SUFFIX)).sorted().toList()) {
                try {
                    out.add((ManifestLine.Header) parse(Files.readAllBytes(f), f).lines().getFirst());
                } catch (IOException | RuntimeException e) {
                    // A half-created or corrupt file is not a run anyone can resume; listing it would
                    // offer an action that fails.
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not list run manifests", e);
        }
        return out;
    }

    public Path directory() {
        return directory;
    }

    private Path fileFor(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("a run id is letters, digits and hyphens only");
        }
        return directory.resolve(runId + SUFFIX);
    }

    private record Parsed(List<ManifestLine> lines, int durableLength) {
    }

    /**
     * Lines up to and including the last newline. Anything after it is a torn append.
     */
    private static Parsed parse(byte[] bytes, Path file) {
        int durable = 0;
        for (int i = bytes.length - 1; i >= 0; i--) {
            if (bytes[i] == '\n') {
                durable = i + 1;
                break;
            }
        }
        String text = new String(bytes, 0, durable, StandardCharsets.UTF_8);
        List<ManifestLine> lines = new ArrayList<>();
        int number = 0;
        for (String raw : text.split("\n", -1)) {
            number++;
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            try {
                lines.add(ManifestCodec.read(line));
            } catch (RuntimeException e) {
                throw new IllegalStateException("run manifest " + file.getFileName()
                        + " is corrupt at line " + number, e);
            }
        }
        if (lines.isEmpty() || !(lines.getFirst() instanceof ManifestLine.Header h)) {
            throw new IllegalStateException("run manifest " + file.getFileName() + " has no header");
        }
        if (h.version() != ManifestLine.VERSION) {
            throw new IllegalStateException("run manifest " + file.getFileName() + " is format version "
                    + h.version() + "; this build reads " + ManifestLine.VERSION);
        }
        return new Parsed(lines, durable);
    }
}
