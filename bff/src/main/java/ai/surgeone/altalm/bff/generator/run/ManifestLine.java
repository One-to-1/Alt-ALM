package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/**
 * One line of a run manifest — a write-ahead log, one JSON object per line (data-generator-spec §3).
 *
 * <p>The sequence for every row is {@link Intent} (fsynced <em>before</em> the write is sent), then
 * {@link Settled} (fsynced after). So the crash window is pinned exactly: a row with an Intent and no
 * Settled may or may not exist in ALM, and resume finds it by identity before sending it again; a row
 * with no Intent was never sent.
 *
 * <p>⚠️ No line holds the real domain or project — only {@link AlmProjectRef#pseudonym()}. Resume and
 * cleanup are handed the project explicitly and must match it ({@code PROJECT_MISMATCH} otherwise),
 * which keeps other teams' project names off disk.
 */
public sealed interface ManifestLine
        permits ManifestLine.Header, ManifestLine.Resumed, ManifestLine.Intent, ManifestLine.Settled,
                ManifestLine.Halted, ManifestLine.Finished, ManifestLine.Deleted {

    /** The manifest format version this code writes and reads. */
    int VERSION = 1;

    /**
     * The first line: everything needed to re-resolve the run byte-identically, given the project.
     *
     * @param runId            the run marker in every name
     * @param seed             the seed the run was resolved with
     * @param digest           the digest the permit was minted for; resume must match it
     * @param projectPseudonym {@link AlmProjectRef#pseudonym()} — never the name
     * @param prefix           the provenance prefix the names were built with (a different prefix
     *                         re-resolves to a different digest)
     * @param counts           the plan's counts
     * @param density          the plan's density
     * @param testSubtypeId    the plan's test subtype option
     * @param containerTypeId  the plan's requirement container subtype option, or null
     * @param defectLookupFields the plan's defect lookup fields option, or null for the default
     * @param richText         P5: the plan's rich-text option (absent in earlier manifests, which is false)
     * @param dateAnchor       the plan's stamped "today", or null
     * @param totalRows        rows in the resolved run
     * @param startedAt        when the run started
     */
    record Header(int version, String runId, long seed, String digest, String projectPseudonym,
                  String prefix, GenerationPlan.Counts counts, GenerationPlan.Density density,
                  String testSubtypeId, String containerTypeId, java.util.List<String> defectLookupFields,
                  boolean richText, LocalDate dateAnchor, int totalRows, Instant startedAt)
            implements ManifestLine {

        public Header {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(digest, "digest");
            Objects.requireNonNull(projectPseudonym, "projectPseudonym");
            Objects.requireNonNull(counts, "counts");
            Objects.requireNonNull(density, "density");
        }

        /** An S7-shaped header: plain memo text. */
        public Header(int version, String runId, long seed, String digest, String projectPseudonym,
                      String prefix, GenerationPlan.Counts counts, GenerationPlan.Density density,
                      String testSubtypeId, String containerTypeId, java.util.List<String> defectLookupFields,
                      LocalDate dateAnchor, int totalRows, Instant startedAt) {
            this(version, runId, seed, digest, projectPseudonym, prefix, counts, density, testSubtypeId,
                    containerTypeId, defectLookupFields, false, dateAnchor, totalRows, startedAt);
        }

        /** An S6-shaped header: the default defect lookups. */
        public Header(int version, String runId, long seed, String digest, String projectPseudonym,
                      String prefix, GenerationPlan.Counts counts, GenerationPlan.Density density,
                      String testSubtypeId, String containerTypeId, LocalDate dateAnchor, int totalRows,
                      Instant startedAt) {
            this(version, runId, seed, digest, projectPseudonym, prefix, counts, density, testSubtypeId,
                    containerTypeId, null, dateAnchor, totalRows, startedAt);
        }

        /** An S2-shaped header: no container subtype. */
        public Header(int version, String runId, long seed, String digest, String projectPseudonym,
                      String prefix, GenerationPlan.Counts counts, GenerationPlan.Density density,
                      String testSubtypeId, LocalDate dateAnchor, int totalRows, Instant startedAt) {
            this(version, runId, seed, digest, projectPseudonym, prefix, counts, density, testSubtypeId,
                    null, null, dateAnchor, totalRows, startedAt);
        }

        /**
         * The plan this run was resolved from, aimed at {@code project}. The caller supplies the
         * project because the manifest deliberately does not know it.
         */
        public GenerationPlan planFor(AlmProjectRef project) {
            return new GenerationPlan(project.domain(), project.project(), seed, counts, density,
                    new GenerationPlan.Options(testSubtypeId, dateAnchor, containerTypeId, defectLookupFields,
                            richText));
        }
    }

    /** A resume began here. Lines after it belong to that resume. */
    record Resumed(Instant at) implements ManifestLine {
    }

    /**
     * Written and fsynced immediately before a row's write is sent.
     *
     * @param seq the row's 1-based position in the resolved run — stable across resumes
     */
    record Intent(int seq, String key, String collection, Instant at) implements ManifestLine {
    }

    /**
     * Written and fsynced after a row's write (or resume's find) returned.
     *
     * @param kind     the generator's classification; only {@link RowOutcome#settles} kinds with an
     *                 id let dependants proceed
     * @param outcome  the write path's own outcome, verbatim ({@code UNKNOWN} for a verified coverage
     *                 row), or null for a recovered row
     * @param requests estimated requests the row cost — see {@link RowOutcome#requests()}
     */
    record Settled(int seq, String key, String collection, RowOutcome.Kind kind, String id,
                   String outcome, boolean verified, boolean retried, String errorId, long elapsedMs,
                   int requests, Instant at) implements ManifestLine {

        /** Whether this line gives the row an id dependants may use. */
        public boolean settles() {
            return RowOutcome.settles(kind) && id != null && !id.isBlank();
        }
    }

    /**
     * The run stopped at {@code key}. Nothing after it was sent.
     *
     * @param detail one line, pseudonymous — never an upstream exception message
     */
    record Halted(String key, RowOutcome.Kind kind, String errorId, String detail, Instant at)
            implements ManifestLine {
    }

    /** Every row settled. */
    record Finished(Instant at) implements ManifestLine {
    }

    /**
     * A cleanup removed (or found already gone) one row this run created — a tombstone (P4a S4,
     * rule 4). Appended after the run's own lines; a later replay skips tombstoned ids without a
     * request, which is what makes a second replay idempotent and free.
     *
     * @param result {@code DELETED} or {@code ALREADY_ABSENT}
     */
    record Deleted(String collection, String id, String result, Instant at) implements ManifestLine {

        public Deleted {
            Objects.requireNonNull(collection, "collection");
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(result, "result");
        }
    }
}
