package ai.surgeone.altalm.bff.generator.run;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One run's open manifest: the lines read so far, and an append that is durable before it returns.
 *
 * <p>{@link #append} writes one JSON line and then calls {@link FileChannel#force(boolean)
 * force(true)}, so when it returns the line is on disk, not in a cache. That ordering is the whole
 * value of the file: the executor appends an Intent and only <em>then</em> sends the write, so after a
 * crash every row that might exist in ALM has an Intent line, and every row without one was never
 * sent.
 *
 * <p>Made only by {@link ManifestStore}. Not thread-safe beyond its own monitor; the executor runs one
 * run at a time. A {@linkplain ManifestStore#snapshot snapshot} has no channel: it answers every
 * query and refuses {@link #append}.
 */
public final class Manifest implements AutoCloseable {

    private final Path path;
    private final FileChannel channel;
    private final List<ManifestLine> lines;

    Manifest(Path path, FileChannel channel, List<ManifestLine> existing) {
        this.path = path;
        this.channel = channel;
        this.lines = new ArrayList<>(existing);
    }

    /**
     * Appends one line and forces it to disk before returning.
     *
     * @throws UncheckedIOException when the line could not be made durable. The caller must stop:
     *                              a write sent after a failed Intent would be outside the log
     */
    public synchronized void append(ManifestLine line) {
        if (channel == null) {
            throw new IllegalStateException("a manifest snapshot is read-only");
        }
        byte[] bytes = (ManifestCodec.write(line) + "\n").getBytes(StandardCharsets.UTF_8);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        try {
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        } catch (IOException e) {
            throw new UncheckedIOException("could not append to the run manifest", e);
        }
        lines.add(line);
    }

    /** The header — always the first line. */
    public synchronized ManifestLine.Header header() {
        return (ManifestLine.Header) lines.getFirst();
    }

    /** Every line so far, in file order. */
    public synchronized List<ManifestLine> lines() {
        return List.copyOf(lines);
    }

    /**
     * Rows that have a settled id, by node key: the first {@link ManifestLine.Settled} line per key
     * whose kind settles the row and that carries an id. Resume skips these.
     */
    public synchronized Map<String, ManifestLine.Settled> settledRows() {
        Map<String, ManifestLine.Settled> out = new LinkedHashMap<>();
        for (ManifestLine line : lines) {
            if (line instanceof ManifestLine.Settled s && s.settles()) {
                out.putIfAbsent(s.key(), s);
            }
        }
        return out;
    }

    /** Keys with at least one Intent line — rows whose write may have been sent. */
    public synchronized Set<String> attemptedKeys() {
        Set<String> out = new LinkedHashSet<>();
        for (ManifestLine line : lines) {
            if (line instanceof ManifestLine.Intent i) {
                out.add(i.key());
            }
        }
        return out;
    }

    /** Ids a cleanup already removed, as {@code collection/id}. */
    public synchronized Set<String> tombstones() {
        Set<String> out = new LinkedHashSet<>();
        for (ManifestLine line : lines) {
            if (line instanceof ManifestLine.Deleted d) {
                out.add(d.collection() + "/" + d.id());
            }
        }
        return out;
    }

    /** Whether the run finished: a Finished line is present. */
    public synchronized boolean finished() {
        return lines.stream().anyMatch(l -> l instanceof ManifestLine.Finished);
    }

    /** The most recent Halted line, if the run's last session ended in one. */
    public synchronized Optional<ManifestLine.Halted> lastHalt() {
        for (int i = lines.size() - 1; i >= 0; i--) {
            ManifestLine line = lines.get(i);
            if (line instanceof ManifestLine.Halted h) {
                return Optional.of(h);
            }
            if (line instanceof ManifestLine.Resumed || line instanceof ManifestLine.Finished) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    public Path path() {
        return path;
    }

    @Override
    public synchronized void close() {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException e) {
            throw new UncheckedIOException("could not close the run manifest", e);
        }
    }
}
