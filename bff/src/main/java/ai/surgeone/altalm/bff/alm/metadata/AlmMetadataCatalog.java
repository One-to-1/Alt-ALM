package ai.surgeone.altalm.bff.alm.metadata;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One {@link AlmMetadataCache} per project.
 *
 * <p>{@code AlmMetadataCache} is deliberately project-scoped — its own javadoc calls a global cache
 * "the exact class of bug ADR 0005 exists to prevent". That was sufficient while the BFF talked to
 * one project. It stopped being sufficient when P1 began reading the tenant's other projects (probe
 * 16): a single cache bound to the credentialed project would have served <em>sandbox</em> columns
 * for a grid over someone else's project, and the result would have looked entirely plausible —
 * same field names, wrong labels, wrong list bindings, silently missing that project's UDFs.
 *
 * <p>This class keeps that guarantee intact by holding a separate cache per project rather than by
 * relaxing the cache's scoping. Every entry point is access-checked first, so metadata cannot become
 * a side channel that reads a project the read policy would refuse.
 */
public final class AlmMetadataCatalog {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(AlmMetadataCatalog.class);

    private final Map<AlmProjectRef, AlmMetadataCache> caches = new ConcurrentHashMap<>();

    /**
     * Lookup lists, cached per project.
     *
     * <p>Held here rather than in {@link AlmMetadataCache} because lists are <strong>project</strong>
     * scoped, not entity scoped — that cache is keyed by entity and lists do not have one. The whole
     * set arrives in a single request, so the natural cache unit is all of them together.
     *
     * <p>A {@code CompletableFuture} for the same reason the field cache uses one: N concurrent
     * callers cause one fetch, not N. And a failed load is removed rather than cached, so a
     * transient error does not pin "this project has no lists" for the life of the process.
     */
    private final Map<AlmProjectRef, CompletableFuture<Map<Integer, AlmList>>> lists =
            new ConcurrentHashMap<>();

    /** Users per project: the generator's detected-by choices (P4a S7). Never logged. */
    private final Map<AlmProjectRef, CompletableFuture<List<AlmUser>>> users = new ConcurrentHashMap<>();

    /** Subtypes, keyed by project+entity — the one metadata read that is scoped to both. */
    private final Map<String, CompletableFuture<List<AlmEntityType>>> typeCache =
            new ConcurrentHashMap<>();
    private final AlmMetadataClient client;
    private final AlmAccessPolicy policy;

    public AlmMetadataCatalog(AlmMetadataClient client, AlmAccessPolicy policy) {
        this.client = client;
        this.policy = policy;
    }

    /** Field descriptors for one entity in one project, fetched once per project. */
    public List<FieldDescriptor> fields(AlmProjectRef project, String entity) {
        return cacheFor(project).fields(entity);
    }

    /**
     * Field descriptors for one <em>subtype</em>, falling back to the entity-level set.
     *
     * <p>The fallback is not defensive padding — it is the normal path for most entities. Only
     * {@code requirement} has subtypes on the probed project; {@code defect}'s types endpoint
     * returns HTTP 500. A caller asking for a type that does not exist should get the best answer
     * available, which is the entity's own field set, not an exception.
     */
    public List<FieldDescriptor> fields(AlmProjectRef project, String entity, String typeId) {
        AlmMetadataCache cache = cacheFor(project);
        if (typeId == null || typeId.isBlank()) {
            return cache.fields(entity);
        }
        try {
            return cache.fields(entity, typeId);
        } catch (RuntimeException e) {
            log.debug("no per-type fields for {} type {} — using the entity-level set",
                    entity, typeId, e);
            return cache.fields(entity);
        }
    }

    /**
     * Relations for one entity in one project — the candidate set for the detail pane's tab strip.
     *
     * <p>Project-scoped for the same reason fields are: the relation set differs per project, and
     * one project's tabs over another's records would be wrong in a way that still renders.
     */
    public List<AlmRelation> relations(AlmProjectRef project, String entity) {
        return cacheFor(project).relations(entity);
    }

    /**
     * An entity's subtypes, cached per project+entity.
     *
     * <p>⚠️ Returns <strong>empty</strong> on failure rather than throwing — same rule as
     * {@link #lists}: a choice list that cannot be read must degrade to "no constraint", never to
     * an error. {@code defect}'s types endpoint 500s, and this is what keeps that from surfacing as
     * a broken detail pane.
     */
    public List<AlmEntityType> types(AlmProjectRef project, String entity) {
        policy.checkRead(project);
        String key = project.domain() + "/" + project.project() + "#" + entity;
        CompletableFuture<List<AlmEntityType>> pending = typeCache.computeIfAbsent(key,
                k -> CompletableFuture.supplyAsync(() -> client.fetchTypes(project, entity),
                        Runnable::run));
        try {
            return pending.join();
        } catch (RuntimeException e) {
            typeCache.remove(key, pending);
            log.debug("no subtypes for {} - the field will offer no choices", entity, e);
            return List.of();
        }
    }

    /**
     * Every lookup list in a project, by id.
     *
     * <p>⚠️ Returns an <strong>empty map</strong> when the lists cannot be read, rather than
     * throwing. A validator that cannot see the lists must fall back to letting values through and
     * letting ALM decide — refusing every lookup value because a metadata read failed would turn a
     * degraded cache into an outage. The caller cannot distinguish "no lists" from "could not read
     * them", which is deliberate: both mean the same thing to a validator, namely *do not judge*.
     */
    public Map<Integer, AlmList> lists(AlmProjectRef project) {
        policy.checkRead(project);
        CompletableFuture<Map<Integer, AlmList>> pending =
                lists.computeIfAbsent(project, p -> CompletableFuture.supplyAsync(
                        () -> client.fetchLists(p), Runnable::run));
        try {
            return pending.join();
        } catch (RuntimeException e) {
            // Not cached: the next caller retries rather than inheriting this failure forever.
            lists.remove(project, pending);
            log.debug("could not read lookup lists for {} - values will not be validated",
                    project.pseudonym(), e);
            return Map.of();
        }
    }

    /**
     * An entity's subtypes, or an exception — never a silent empty list on failure.
     *
     * <p>The strict twin of {@link #types}, for the record generator (P4a S2). The difference is
     * only in what a <em>failure</em> means: a read that succeeds and returns no subtypes is still
     * an empty list (most entities have none), but a read that fails throws
     * {@link MetadataUnavailableException} instead of degrading to "no subtypes". A generator that
     * planned requirements against a silently empty subtype set would have no
     * {@code has-direct-coverage} to consult, and would plan a different run without saying so.
     *
     * <p>Shares {@link #types}' cache and its single-flight, so a strict and a lenient caller asking
     * together cause one fetch. That is safe because neither path ever caches a failure — the lenient
     * one removes its failed future rather than storing an empty result — so there is no "poisoned"
     * empty entry for a strict caller to mistake for success. Every cached value was a successful
     * read.
     *
     * <p>⚠️ "Successful" means the HTTP read succeeded and the body parsed as JSON. A 200 whose body
     * has no {@code types} array still parses to an empty list ({@link AlmEntityTypeParser} is
     * lenient by design and shared with the UI path). A caller for which an empty subtype set is
     * implausible — {@code requirement} has eight on the captured project, {@code Undefined}
     * among them — should treat empty as a refusal itself.
     *
     * @throws MetadataUnavailableException when the read fails; the access policy's own refusal is
     *                                      <em>not</em> converted, since "may not read" and "could
     *                                      not read" are different answers
     */
    public List<AlmEntityType> typesStrict(AlmProjectRef project, String entity) {
        policy.checkRead(project);
        String key = project.domain() + "/" + project.project() + "#" + entity;
        CompletableFuture<List<AlmEntityType>> pending = typeCache.computeIfAbsent(key,
                k -> CompletableFuture.supplyAsync(() -> client.fetchTypes(project, entity),
                        Runnable::run));
        try {
            return pending.join();
        } catch (RuntimeException e) {
            // Removed exactly as types() removes it, so the next caller — strict or not — retries.
            typeCache.remove(key, pending);
            throw new MetadataUnavailableException(
                    "could not read the subtypes of " + entity + " in " + project.pseudonym(),
                    unwrap(e));
        }
    }

    /**
     * Every lookup list in a project, or an exception — never a silent empty map on failure.
     *
     * <p>The strict twin of {@link #lists}. The lenient one's javadoc explains why a validator wants
     * "could not read" and "no lists" to look the same; a generator wants the opposite, because it
     * <em>chooses</em> lookup values from these lists, and an empty map would mean every lookup
     * field is planned as free text against a project whose lists simply did not load.
     *
     * <p>Shares {@link #lists}' cache and single-flight; as with {@link #typesStrict}, no failure is
     * ever cached by either path, so a cached map is always a successful read.
     *
     * @throws MetadataUnavailableException when the read fails
     */
    public Map<Integer, AlmList> listsStrict(AlmProjectRef project) {
        policy.checkRead(project);
        CompletableFuture<Map<Integer, AlmList>> pending =
                lists.computeIfAbsent(project, p -> CompletableFuture.supplyAsync(
                        () -> client.fetchLists(p), Runnable::run));
        try {
            return pending.join();
        } catch (RuntimeException e) {
            lists.remove(project, pending);
            throw new MetadataUnavailableException(
                    "could not read the lookup lists of " + project.pseudonym(), unwrap(e));
        }
    }

    /**
     * The project's users, or an exception — never a silent empty list on failure. Cached and
     * single-flight like {@link #listsStrict}; a failure is never cached, and {@link #invalidate}
     * clears it. An <em>empty</em> successful answer is returned as empty: whether that is
     * acceptable is the caller's call.
     *
     * @throws MetadataUnavailableException when the read fails
     */
    public List<AlmUser> usersStrict(AlmProjectRef project) {
        policy.checkRead(project);
        CompletableFuture<List<AlmUser>> pending = users.computeIfAbsent(project,
                p -> CompletableFuture.supplyAsync(() -> List.copyOf(client.fetchUsers(p)), Runnable::run));
        try {
            return pending.join();
        } catch (RuntimeException e) {
            users.remove(project, pending);
            throw new MetadataUnavailableException(
                    "could not read the users of " + project.pseudonym(), unwrap(e));
        }
    }

    /**
     * The failure itself rather than the {@link java.util.concurrent.CompletionException} that
     * {@link CompletableFuture#join} wraps it in, so a caller's diagnostics name the real cause.
     */
    private static Throwable unwrap(RuntimeException e) {
        return e instanceof java.util.concurrent.CompletionException && e.getCause() != null
                ? e.getCause()
                : e;
    }

    /**
     * One list by id, or empty when this project has no such list.
     *
     * <p>Empty is a normal answer: a field's {@code listId} is instance-specific, and a project that
     * does not define it is not an error condition.
     */
    public java.util.Optional<AlmList> list(AlmProjectRef project, int listId) {
        return java.util.Optional.ofNullable(lists(project).get(listId));
    }

    /**
     * The cache for one project, created on first use.
     *
     * <p>Access-checked here rather than only at the read client, because "which fields exist"
     * is itself information about a project.
     */
    public AlmMetadataCache cacheFor(AlmProjectRef project) {
        policy.checkRead(project);
        return caches.computeIfAbsent(project, p ->
                new AlmMetadataCache(p.domain(), p.project(),
                        entity -> client.fetchFields(p, entity),
                        entity -> client.fetchRelations(p, entity),
                        (entity, typeId) -> client.fetchTypeFields(p, entity, typeId)));
    }

    /** Drops one project's cached metadata — the operator's "refresh metadata" lever (ADR 0005). */
    public void invalidate(AlmProjectRef project) {
        AlmMetadataCache cache = caches.get(project);
        if (cache != null) {
            cache.invalidateAll();
        }
        // Lists are customization too, and an operator refreshing metadata after editing a
        // list-of-values expects the new items — leaving them cached would make the lever look
        // broken for the one change most likely to prompt pulling it.
        lists.remove(project);
        users.remove(project);
        typeCache.keySet().removeIf(
                k -> k.startsWith(project.domain() + "/" + project.project() + "#"));
    }

    /** Projects with metadata currently cached. */
    public Set<AlmProjectRef> cachedProjects() {
        return Set.copyOf(caches.keySet());
    }
}
