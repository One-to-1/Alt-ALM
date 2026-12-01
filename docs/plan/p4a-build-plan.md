# P4a build plan — the generator over the existing write path

Produced 2026-11-26 by a design workflow: four readers mapped the code the generator builds on, three
independent plans were drafted (MVP-first, risk-first, test-first), three judges scored them against
the code, and one plan was synthesised from the winner (MVP-first) with every judge-found fatal flaw
fixed. **It is a plan, not a record of facts**: every API claim in it defers to `live-probe-log.md`,
and anything marked as a probe to run is UNVERIFIED until that probe runs.

## Status

| Slice | State |
|---|---|
| S1 write-path hardening + doc corrections | ✅ 49709f4, 4868c34 |
| S2 gate, PRNG, names, resolver, dry-run preview, probe 42 | ✅ e0dad4c, 25fa43a, + live preview contract test |
| S3 GeneratorWriter, manifest, executor, first sandbox run | ✅ two live runs, 11/11 rows each, 117–135 rows/min; coverage answered 201 (not the 5xx probes 38/39 saw) |
| S4 cleanup (manifest replay + run-scoped sweep) | ✅ both live: replay removed run fc9bab (11/11), sweep removed 65416a without its manifest (11/11), 0 refused. Added: containers holding a non-run record are kept; coverage FK OR-lists are a 500, so the sweep queries one requirement at a time |
| S5 HTTP API (config, preview, async run, status, resume, cleanup) | ✅ live through the running BFF: two previews agree apart from the run id; stale digest 400, second start 409; run 01bde0 RUNNING→FINISHED 11/11 at 130 rows/min; cleanup REPLAY 11/11, sandbox back to baseline; all 8 non-sandbox projects 403 NOT_ALLOWLISTED (dev box allowlists `@sandbox`). Added: `@enrolled` allowlist entry, allow-non-sandbox default true, cleanup execute needs `previewedDigest`, seed travels as a string |
| S6 breadth A (release branch, requirement trees, req-traces, milestones) | ✅ probe 43/43b (4ee47a2) + code b3a79e6, 1100 BFF tests; live through the BFF: run 6757b4 39/39 at 154 rows/min, every write 201, delta = preview counts exactly, tree 2/4/8, 6/6 dated children strictly inside, 6 traces with no self/reverse, 7 coverage on leaves only; REPLAY cleanup 39/39, back to baseline. Deviations: releases always inside a planned release folder (`releasesPerFolder`, a release at the root is UNVERIFIED); `REQ_TARGET` (target-rel/target-rcyc PUT) **deferred** to a later slice; a missing trace shape is an `unverified` note + preview problem, not a refusal; wire counts are boxed so pre-S6 clients still work |
| S7 breadth B (design-steps, test/step parameters, defects, defect-links) | ✅ probe 44 (5f0e9bc) + code 1f298ec, 1335 BFF tests; live through the BFF: run 475524 33/33, every write 201, delta = preview counts, defects carry a real user and list-drawn lookups, step-parameters one per pair and read back, defect links to defects/requirements/tests; REPLAY cleanup 33/33 back to baseline. The first live cleanup found the cleaner asking a defect for `parent-id` (400) — fixed. Deviations: step-parameters are on by `stepParameterDensity` (no separate toggle — probe 44 verified them); test-parameters are created through the record path with exactly ParameterService's body (name, parent-id, ref-count 0, description) rather than through the service; no `default-value` on create (UNVERIFIED there); the default defect-lookup list is soft (a missing default field is noted, an operator-named one is a problem); no users is a preview problem only when defects are planned; the three duplicate-link 500s are now `AlmKnownRefusals` |
| S8 SPA Generator panel | ✅ c601b15 + fix; 1336 BFF + 193 SPA tests. Live in Firefox: refusal with no Run on a non-allowlisted (writable) project; sandbox preview of 56 rows over the full DAG; run 56/56 at 149 rows/min, no UNKNOWN; coverage and defect links visible in their modules; REPLAY cleanup 56/56, sweep 0, delta back to baseline; light and dark. Deviations: the panel stays open across a project switch (keyed by project, so its state resets) — the live check depends on switching; an "Open an earlier run" box resumes or cleans up a run by id. **P4a is complete.** |

Deviations found while building S2: test subtypes exist (18 — probe 42; the plan assumed they might be
empty), `ResolvedRun` also carries `dateAnchor` and `problems`, `ProjectContext` carries `unverified`,
link shapes come from a read-only `LinkShapes` bean (no write service behind the planner), and the row
limit is checked against the worst case so it never depends on the seed. Open for S3/S5: whether a
preview with problems may be executed.

## Approach

This plan starts from mvp-first, which scored highest and was the only plan the judges found no fatal flaw in. It fixes every fatal flaw the judges raised against any of the three plans, and takes the safety and testability ideas from risk-first and test-first. The generator is a new package, `ai.surgeone.altalm.bff.generator`, and runs in-process. It writes only through the existing `RecordService`, `LinkService` and `ParameterService`, never through `AlmWriteClient` and never through a RestClient. Exactly one generator class, `GeneratorWriter`, holds those services, and every write method on it requires a `WritePermit` that only `GeneratorGate` can create. Deletes additionally require a `DeletionTicket` that only the manifest reader and the per-run sweep can create.

Fixes to the judges' fatal flaws, each checked against the code:
- **Test subtype.** AlmEntityType.java:9-11 says `test` returns an empty types list. The test subtype is therefore a plan option with default `MANUAL` (probe 4, live-probe-log L168). It is validated against `typesStrict(test)` only when that list is non-empty. This conflicts with api-ref L609, which reports 18 test types. Probe 42 settles it with one GET.
- **Exceptions after the POST.** RecordService.create L137-139 runs its verify read after the POST, and `singleIdWhere` (L350-374) catches only UnsupportedOperationException. So a read failure after a write that may have committed currently escapes as IllegalArgumentException or ReadFailedException. That bug is fixed centrally in `AlmWriteClient.verify`: a finder that throws leaves the result UNKNOWN and unresolved. The generator classifies conservatively on top of that: only the three exception types known to fire before any I/O count as NOT_SENT. Resume always runs find-before-create for every row that has no settled id, so a wrong label cannot turn into a duplicate row.
- **Session discard.** The existing `AlmSessionPool.discard` (L126-133) logs the session out, and per probe 13 logout ends the shared authentication. A new `drop()` releases the slot without calling logout.
- **New writable entities.** Milestones and step-parameters go into a write-only map that only `RecordService.writableEntityOf` reads. They do not go into ENTITY_OF (that would add a module, a grid and attachments) or RELATED_COLLECTION_OF (readCollectionOf L89-92 would then add tabs). `entityOf` is also left alone, because `GridService.entityOf` at L333 would otherwise open a grid read.
- **Defect identity.** Defects have no parent-id, so their identity is `{name}` only.
- **Pseudonym-only manifests.** Resume and cleanup take the project explicitly and require `AlmProjectRef.pseudonym()` to equal the manifest header.
- **Ambiguous link tables.** Link shapes are chosen by `TabDto.Table.targetCollection` (TabDto.java:46) plus ownerField. Requirements have two req-trace tables (from and to), and this rule picks the right one.
- **Routing-guard depth.** `ApiIsReadOnlyTest.reachesWriteClient` gives up below depth 3 (L136-151). The controller therefore holds `GeneratorService`, which holds the concrete `GeneratorWriter`, which holds RecordService, which holds AlmWriteClient. That chain reaches it within the bound.

Ordering: harden the shared write path first. It is small and also fixes real SPA bugs. Then build in this order: gate and deterministic dry-run (read-only), the executor with a write-ahead manifest and the first real interlinked run, cleanup, the HTTP API, two breadth slices each gated on a sandbox probe, and finally the SPA panel. Every live check writes only to the sandbox, with the local BFF stopped for -Pcontract. Records are named `ALTALM-GEN-<runid>-<CODE>-<nnn>`, kept rather than deleted (except where the cleanup slice deletes its own test data), and checked through the probe_state.py snapshot delta, never absolute counts. All line references are to commit 3fff181. Nothing was built or run while producing this plan.

## Slices

### S1 - Harden the shared write path for volume, and correct the docs implementers will load

**Goal.** Make three things hold before any generator code exists:
- A write that may have committed never escapes as an exception.
- A dead session is never returned to the pool.
- The probe-9 retry looks up names in the metadata of the project actually written.

These are latent bugs on the SPA path too. Today a read timeout on a POST, or a failed verify read after a 5xx, surfaces as 400/500 instead of a 502 UNKNOWN, which invites a duplicating retry.

Also fix the spec and skill errors so that later slices are not built on them.

**Files.**

- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmWriteClient.java (attempt L255-288: catch RestClientException after borrow; verify L210-215: a finder that throws leaves the result unchanged; 401 -> pool.drop; class javadoc L30-32 stale 'sandbox-only' claim)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmWriteOutcome.java (javadoc L20-24 now describes real behaviour)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/session/AlmSessionPool.java (NEW public void drop(AlmSession))`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmFieldResolver.java + AlmMetadataFieldResolver.java (ctor L24 loses the bound project; byPhysicalName L30 gains AlmProjectRef)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/config/AlmConfiguration.java (L239-242: resolver over AlmMetadataCatalog, not policy.sandbox())`
- `EDIT docs/plan/data-generator-spec.md (L209 milestone start/end-date; L222/L312/L459 target-rel/rcyc verified by probe 33; L236-238 step-parameter used-by-owner-type + actual-value; L419-425 verify is the caller's finder; L517-519 AC13 ref-count clause removed (probe 9 fixture r4b-test-parameter-final.json); L27 milestones/step-parameters 'pending probe'; §2.4/§2.5 provenance adds design-step/test-parameter, step-parameter as nameless; §6 token MUST deferred to P5 per implementation-plan L558-560)`
- `EDIT .claude/skills/alm-data-gen/SKILL.md (L62 'check Required'; L72 per-list read -> one GET customization/used-lists; L142-143/L180-183 bulk writes -> single-entity only (probe 29); L160 hardcoded type ids -> discover (ADR 0005); L168/L200 five verified defect-link endpoint types (probe 38); L198 release root via {parent-id[-1]} first (probe 15); add coverage-always-5xx, duplicate-link 500s, root-subject-folder refusal, AlmKnownRefusals)`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/alm/write/AlmWriteClientTest.java`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/alm/session/AlmSessionPoolTest.java`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/alm/write/AlmWriteSafetyTest.java (or the existing resolver test)`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/api/RecordControllerTest.java`

**Interfaces.**

AlmWriteClient.attempt (behaviour only):
- A RestClientException thrown after the session is borrowed becomes `AlmWriteResult.unknown("transport", e.getClass().getSimpleName(), false)`. This uses the existing factory at AlmWriteResult.java:58.
- The exception message is never echoed, because it can carry the host.
- The session is then `pool.drop(session)`'d, since its connection state is unknown.
- Connect failures are treated the same way, conservatively: they cost one verify, and the verify finds nothing.
- `send()` L219-246 already refuses the probe-9 retry when there is no body naming a physical column, so a transport UNKNOWN is never re-POSTed. A test pins this.
- HTTP 401: `pool.drop(session)` instead of `release`. The result stays REJECTED, with errorId `session-expired` when ALM gave none.
- The borrow timeout and interrupt still throw. Nothing was sent.

AlmWriteClient.verify(AlmWriteResult, Supplier<Optional<String>>):
- A finder that throws a RuntimeException returns the result unchanged: UNKNOWN and unresolved. Only the exception class is logged.
- This covers RecordService.create/update/delete and AttachmentService in one place.

AlmSessionPool:
- `public void drop(AlmSession s)` decrements `live` and does NOT call `closer`. Logout ends the whole authentication (probe 13), so the server is left to idle the session out.
- The existing private `discard` and the public `evict` (L117) are unchanged.

AlmFieldResolver:
- `Optional<Resolved> byPhysicalName(AlmProjectRef project, String entity, String physicalName)`.
- `AlmMetadataFieldResolver(AlmMetadataCatalog catalog)`.
- AlmWriteClient.send passes the project through from create/update/delete/upload.

**Tests.** AlmWriteClientTest (MockRestServiceServer):
- `withException(new SocketTimeoutException())` on POST and on DELETE gives UNKNOWN with errorId `transport`.
- Exactly one request is made: no probe-9 retry.
- `drop` is called, not `release`.
- The message text is absent from errorTitle.
- A 401 response gives REJECTED `session-expired` and `drop` is called.
- A borrow timeout throws with zero requests.
- verify() with a finder throwing IllegalArgumentException or ReadFailedException returns UNKNOWN with `needsVerification()` true.

AlmSessionPoolTest:
- After drop, the closer is never invoked.
- The next borrow creates a new session.
- live is never above maxSize.

Resolver test:
- A 500 `missing required field TP_REF_COUNT` against a non-sandbox AlmProjectRef consults that project's catalog. A per-project mock catalog proves the sandbox catalog is not touched.

RecordControllerTest:
- A transport UNKNOWN maps to 502 with an `outcome: UNKNOWN` body.
- A verify-read failure after a 5xx maps to 502 UNKNOWN, no longer 400.

The SPA writeClient tests stay unchanged and green. ApiIsReadOnlyTest stays green.

**Live check.** 1. Stop the local BFF: the -Pcontract logout hazard (CLAUDE.md 2026-08-20) applies.
2. Run `./mvnw test -Pcontract` in bff/, without `clean` because OneDrive locks bff/target. Expect the 2026-08-21 count of 438 or more, all green, and no new UNKNOWN rows in the probe_state.py delta beyond the suite's known ones.
3. Start the BFF. In the Firefox agents profile (Marionette :2828, --connectExisting), create and then delete one `ALTALM-S1-*` requirement in the sandbox, to confirm the UI write path is unchanged.

**Risks.** - The transport-to-UNKNOWN change is visible in the SPA: a write timeout now shows the unknown tone (reload, never Retry). That is the intended semantics.
- A connect failure that sent nothing is still reported UNKNOWN. This is conservative and costs one verify GET.
- Whether a 401 commits nothing is UNVERIFIED beyond probe 13's XSRF case. For that reason nothing auto-retries after a 401: the generator halts and resumes with find-first.
- Changing the AlmFieldResolver signature touches every write. It is small, but it is the shared path, so keep all 428+ BFF tests green.
- The doc edits touch normative spec sections. Cite each one to its probe.

### S2 - Gate, permit, strict metadata, deterministic resolver and dry-run preview (read-only; probe 42)

**Goal.** Make it impossible, by construction, for generator code to write without passing all four checks:
- the generator allowlist, empty by default;
- enrolment;
- the non-sandbox switch, off by default;
- the execute switch, off by default.

Then turn a plan, a seed and a strictly loaded project context into a byte-reproducible ResolvedRun. Validate every row with AlmWriteValidator.validate, and render a dry-run preview that carries a digest.

The DAG in this slice is the walking skeleton only: test-folder, test, a flat requirement set under root 0, and requirement-coverage. Probe 42 is read-only and settles the unknowns that later slices rely on.

**Files.**

- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorProperties.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorGate.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/WritePermit.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/Refusal.java + GeneratorRefusedException.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/GenEntity.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/SplitMix64.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/ProvenanceNames.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/GenerationPlan.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/GenNode.java + FieldValue.java + ResolvedRun.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/PlanResolver.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/CanonicalJson.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/ProjectContext.java + ProjectContextLoader.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/DryRunPreview.java + PreviewRenderer.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/config/AlmConfiguration.java (L44 @EnableConfigurationProperties adds GeneratorProperties; extract the DOMAIN/PROJECT parse at L162-176 into AlmProjectRef.parse)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/read/AlmProjectRef.java (NEW static AlmProjectRef parse(String))`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/AlmEntityType.java + AlmEntityTypeParser.java (has-direct-coverage)`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/MetadataUnavailableException.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/AlmMetadataCatalog.java (typesStrict, listsStrict; lenient types() L103 / lists() L127 untouched)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/read/AlmQuery.java (filterPrefix; quoteIfNeeded L290-296 also quotes the NOT/OR/AND keywords; filterAnyOf L106 quotes multi-word values)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/LinkService.java (public shapeFor; linkWith; link() L73 delegates)`
- `EDIT bff/src/main/resources/application.properties (alt-alm.generator.* safe defaults)`
- `EDIT .gitignore (generator-runs/)`
- `NEW scripts/probe/probe-gen-reads.py (probe 42, GETs only) + EDIT docs/research/live-probe-log.md`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/GeneratorGateTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/GeneratorIsGatedTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/plan/SplitMix64Test.java, ProvenanceNamesTest.java, PlanResolverTest.java, PlanInvariantsTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/DryRunGoldenTest.java + bff/src/test/resources/generator/project-context-sandbox.json (masked) + golden-s2.json`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/ProjectContextLoaderTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/metadata/AlmEntityTypeParserTest.java`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/alm/read/AlmQueryTest.java`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/api/LinkServiceTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/contract/GeneratorPreviewContractTest.java (tagged contract)`

**Interfaces.**

**GeneratorProperties** (`@ConfigurationProperties("alt-alm.generator")`)
- `List<String> allowedProjects = List.of()`: 'DOMAIN/PROJECT' entries, or the symbolic '@sandbox' meaning policy.sandbox(). Empty means refuse everything.
- `boolean allowNonSandbox = false`
- `boolean executeEnabled = false`
- `String prefix = "ALTALM-GEN"`: must match `^ALTALM-[A-Z0-9-]+$`.
- `Path manifestDir = Path.of("generator-runs")`
- `int maxRowsPerRun = 500`

**Refusal**: `record Refusal(Code code, String detail)` with `enum Code { NOT_ALLOWLISTED, NOT_ENROLLED, NON_SANDBOX, EXECUTE_DISABLED, MISSING_SEED, PLAN_INVALID, PLAN_CHANGED, METADATA_UNAVAILABLE, ROOT_UNRESOLVED, RUN_EXISTS, RUN_IN_PROGRESS, PROJECT_MISMATCH }`. The detail uses `AlmProjectRef.pseudonym()` only. `final class GeneratorRefusedException extends RuntimeException { Refusal refusal(); }`

**WritePermit**: `public final class WritePermit` with a package-private constructor `WritePermit(AlmProjectRef project, String runId, String digest)`, plus accessors.

**GeneratorGate** (`@Component GeneratorGate(GeneratorProperties, AlmAccessPolicy)`). It makes no ALM call.
- At construction it fails fast if an allowlisted project is not in `policy.readableProjects()`. The message names the property, never a value.
- `AlmProjectRef requirePlannable(AlmProjectRef p)`: refuses NOT_ALLOWLISTED, then NOT_ENROLLED (`!policy.isWritable(p)`), then NON_SANDBOX (`!policy.isSandbox(p) && !allowNonSandbox`).
- `WritePermit permit(AlmProjectRef p, String runId, String previewedDigest, String currentDigest)`: runs requirePlannable, then EXECUTE_DISABLED, then PLAN_CHANGED on any digest inequality.
- `void checkPlan(GenerationPlan)`: PLAN_INVALID for negative counts, a total over maxRowsPerRun, or a density outside [0,1].

**GenEntity** is the CLOSED collection allowlist: `enum GenEntity(String collection, String entity, String code, boolean named)`. S2 values: TEST_FOLDER(test-folders,TFLD), TEST(tests,TEST), REQUIREMENT(requirements,REQ), REQ_COVERAGE(requirement-coverages,null,false).

**SplitMix64**: `final class SplitMix64 { SplitMix64(long seed); long nextLong(); int nextInt(int bound); boolean chance(double p); <T> T pick(List<T>); SplitMix64 stream(String label) }`. stream() seeds from `seed ^ mix64(fnv1a64(label))`. It is hand-rolled so the bytes never depend on the JDK.

**ProvenanceNames**
- `static String newRunId(SecureRandom)` gives 6 lower-case hex characters, never derived from the seed.
- `static String name(String prefix, String runId, GenEntity e, int ordinal)` gives e.g. `ALTALM-GEN-8f3a1c-REQ-014` and asserts `[A-Za-z0-9-]` only.
- `static String runPrefix(String prefix, String runId)`

**GenerationPlan**
- `record GenerationPlan(String domain, String project, Long seed, Counts counts, Density density, Options options)`
- `Counts(int testFolders, int testsPerFolder, int requirements)`
- `Density(double coveragePerRequirement)`
- `Options(String testSubtypeId /*default MANUAL*/, LocalDate dateAnchor)`. dateAnchor is null until it is stamped at preview, and it is then part of the digest.

**Resolved model**
- `sealed interface FieldValue permits Literal(String), Ref(String nodeKey), Root(String collection)`
- `record GenNode(String key, GenEntity entity, int level, LinkedHashMap<String,List<FieldValue>> fields, LinkedHashMap<String,FieldValue> identity, List<String> dependsOn)`
- `record ResolvedRun(String runId, long seed, String digest /*SHA-256 of CanonicalJson(nodes + context.fingerprint)*/, List<GenNode> nodes, SortedMap<String,Integer> counts, List<String> unverified)`

**ProjectContext**: `record ProjectContext(AlmProjectRef project, Map<String,String> rootIds, List<AlmEntityType> requirementTypes, List<AlmEntityType> testTypes /*may be empty*/, Map<Integer,AlmList> lists, Map<String,TabDto.Link> linkShapes, String fingerprint)`

**ProjectContextLoader** (`@Component ProjectContextLoader(AlmMetadataCatalog, AlmEntityClient, LinkService, GeneratorGate)`)
- `ProjectContext load(AlmProjectRef p)`.
- It calls `gate.requirePlannable` FIRST, then `catalog.invalidate(p)` (L169), so a preview never resolves against stale customization.
- Roots come from `entities.treeRoots(p).resolve("requirements"/"test-folders")` (AlmTreeRoots L65-88). An IllegalStateException becomes ROOT_UNRESOLVED.
- Types come from `typesStrict`. It refuses METADATA_UNAVAILABLE on a read failure, on empty requirement types, and when no requirement type has hasDirectCoverage=Y.
- Empty test types are NOT a refusal.

**AlmMetadataCatalog** additions
- `List<AlmEntityType> typesStrict(AlmProjectRef, String entity) throws MetadataUnavailableException`: a 200 with an empty list returns empty, while a read failure throws.
- `Map<Integer,AlmList> listsStrict(AlmProjectRef) throws MetadataUnavailableException`.
- Never call types for `defect`: that endpoint 500s.

**AlmEntityType**: `record AlmEntityType(String id, String name, Optional<Boolean> hasDirectCoverage)`, plus an explicit `AlmEntityType(String id, String name)` constructor so existing call sites compile.

**AlmQuery**: `AlmQuery filterPrefix(String field, String prefix)` refuses whitespace and `* ; [ ] } "`, then emits `{field[prefix*]}`.

**LinkService**
- `public TabDto.Link shapeFor(AlmProjectRef p, String ownerCollection, String linkCollection, String targetCollection, String ownerFieldOrNull)` picks from `tabs.strip(p, ownerCollection)` (TabService L66) the single Table with `link()!=null`, `link.collection==linkCollection`, `table.targetCollection()==targetCollection` and, when given, ownerField. Zero or several matches throw IllegalArgumentException.
- `public WriteDto.WriteResponse linkWith(AlmProjectRef p, TabDto.Link shape, String ownerId, String targetId)` is the body of today's link() L97-110, with the same digit and self checks. link() delegates to it.

**PlanResolver**: `final class PlanResolver { ResolvedRun resolve(GenerationPlan, ProjectContext, String runId, long seed) }`. It is pure: no clock and no I/O. By construction:
- no parent-id is ever -1;
- tests are never placed under the test-folder root (probe 38);
- requirement type-id is drawn from types with hasDirectCoverage=Y;
- test subtype-id is the plan option, validated against testTypes only when that list is non-empty; when it is empty, an entry is added to `unverified`;
- coverage pairs are a deduplicated set;
- identities: named nodes use {name, parent-id}; coverage uses {requirement-id, test-id} plus shape.fixed.

**PreviewRenderer**: `DryRunPreview render(ResolvedRun, ProjectContext, AlmWriteValidator)`.
- `record DryRunPreview(String runId, String seed, String digest, LocalDate dateAnchor, SortedMap<String,Integer> counts, List<List<String>> levels, Map<String,List<SampleField>> samples /*AlmEntityBody.orderedFieldNames() order, Ref shown as <REQ-003>*/, List<RowProblem> problems, int estimatedRequests, List<String> unverified)`.
- Every node passes through `validator.validate` (AlmWriteValidator L137), with Ref and Root replaced by the placeholder '1'.

**Tests.** GeneratorGateTest (Mockito AlmAccessPolicy):
- An empty allowlist refuses the sandbox.
- '@sandbox' resolves.
- Enrolled but not allowlisted gives NOT_ALLOWLISTED.
- An allowlisted project that is not enrolled fails construction.
- A non-sandbox project gives NON_SANDBOX by default.
- permit() gives EXECUTE_DISABLED by default and PLAN_CHANGED on a digest mismatch.
- The detail never contains the domain or project string.

GeneratorIsGatedTest (source and reflection scan over src/main/java/.../generator/**):
- no RestClient, RestTemplate, HttpClient, HttpMethod.POST/PUT/DELETE or `AlmWriteClient` token;
- only GeneratorWriter, once it exists in S3, declares a field of type RecordService, LinkService, ParameterService or AttachmentService;
- `new WritePermit(` appears only in GeneratorGate.java.

SplitMix64Test: known-answer vectors; drawing from stream("REQ") does not shift stream("TEST"); no `new Random(`, `SplittableRandom` or `System.nanoTime` appears in generator/**.

ProvenanceNamesTest: every name matches `^ALTALM-GEN-[0-9a-f]{6}-[A-Z]+-\d{3,}$` and passes `AlmQuery.filter("name", n)`.

PlanInvariantsTest (200 seeds): every invariant listed in the interfaces, plus topological order (each dependsOn entry has a lower index).

DryRunGoldenTest: the masked context fixture with runId '000000' and seed 42 gives CanonicalJson byte-equal to golden-s2.json. Seed 43 differs. A bad option (an unknown subtype when testTypes is non-empty) appears in `problems` and does not throw.

ProjectContextLoaderTest:
- A non-allowlisted project gives verifyNoInteractions(catalog, entities, links): zero ALM calls (AC1).
- typesStrict throwing gives METADATA_UNAVAILABLE.
- Empty test types gives no refusal plus an `unverified` entry.
- An AlmTreeRoots failure gives ROOT_UNRESOLVED.

AlmEntityTypeParserTest over tests/fixtures/customization-requirement-types.txt: has-direct-coverage is Y for 0,3,5,6,66 and N for 1,2,4.

AlmQueryTest: filterPrefix encodes correctly and refuses each forbidden character; filter("status","NOT") is quoted; filterAnyOf quotes 'Not Completed' (probe 26 regression).

LinkServiceTest: shapeFor over the relation fixtures gives requirements->requirement-coverages->tests = {requirement-id, test-id, entity-type=test}; req-traces with ownerField from-req-id is unambiguous and without it throws; link() behaviour is unchanged.

**Live check.** Probe 42 (GETs only, sandbox, masked output, logged to live-probe-log.md) settles five questions:
- (a) What GET customization/entities/test/types returns: the count only, which settles the conflict between AlmEntityType.java:9-11 and api-ref L609.
- (b) Whether {name[ALTALM*]} on requirements matches the existing ALTALM- probe rows, confirming '*' is a wildcard.
- (c) Whether {name[<known name, case-flipped>]} is case-sensitive.
- (d) The shape of GET customization/users: capture a fixture with usernames replaced by user-01 and similar, and hand-review the masking.
- (e) Whether any used-lists Items entry carries nested Items.

GeneratorPreviewContractTest (-Pcontract, local BFF stopped):
- Allowlist the sandbox ('@sandbox') and preview a 50-row plan through the real catalog and validator.
- Assert zero problems.
- Assert the roots match probe 15: requirements 0, test-folders 2, release-folders 1.
- Assert the requirement sample order is name, parent-id, type-id (api-ref §6.1).
- A counting ClientHttpRequestInterceptor on the test's RestClient asserts zero POST, PUT or DELETE.
- A preview against another enrolled project is refused NOT_ALLOWLISTED with zero requests.

**Risks.** - Probe 42(a) may show that test types are non-empty. In that case validation against them becomes active, which is the correct behaviour.
- Invalidating the catalog on every preview also drops the UI's cached metadata for that project, costing about 15 GETs per preview. That is acceptable for an operator action.
- Per-type field narrowing silently falls back to entity-level fields (catalog L76-82). Probe 25 found that per-type sets differ little, so this is listed in `unverified` rather than made strict.
- Fixing the quoting of grammar keywords changes how SPA filters are sent. It only ever adds quotes, which probe 26 shows is the correct form.
- Golden-file churn: keep the word list tiny and frozen.

### S3 - GeneratorWriter, write-ahead manifest, executor, resume: first interlinked sandbox run

**Goal.** Execute a previewed ResolvedRun one row at a time in sequence, through one writer class:
- Fsync an Intent line before each POST and a Settled line after it.
- Treat a row as settled only when it has an id.
- Halt on everything else.
- Resume by finding each unsettled row by identity before re-sending anything.

This produces the first gated, provenance-prefixed dataset in the sandbox and the first throughput numbers. It is invoked in-process from a contract test, with no HTTP yet.

**Files.**

- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorWriter.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/RowOutcome.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/run/ManifestLine.java (sealed: Header, Intent, Settled, Halted, Finished)`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/run/ManifestStore.java + Manifest.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/run/GeneratorExecutor.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/run/RunProgress.java + Throughput.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/RecordService.java (NEW public Optional<String> findByIdentity wrapping singleIdWhere L350-374)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/read/AlmEntityClient.java (NEW pageAll)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/GeneratorWriterTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/run/GeneratorExecutorTest.java (scripted fake writer)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/run/ResumeTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/run/ManifestStoreTest.java (@TempDir)`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/api/RecordServiceTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/read/AlmEntityClientPagingTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/contract/GeneratorRunContractTest.java (tagged contract)`

**Interfaces.**

**RowOutcome**: `record RowOutcome(Kind kind, String id, String outcome, boolean verified, boolean retried, String errorId, String detail, long elapsedMs)` with `enum Kind { COMMITTED, VERIFIED_UNKNOWN, UNRESOLVED_UNKNOWN, REJECTED, NOT_SENT, MAY_HAVE_COMMITTED, RECOVERED }` and `boolean settled()`, which returns `id != null && (COMMITTED || VERIFIED_UNKNOWN || RECOVERED)`.

**GeneratorWriter** (`@Component final class GeneratorWriter(GeneratorGate, RecordService, LinkService, ParameterService, AlmEntityClient)`) is the only generator class holding a write service.
- `RowOutcome create(WritePermit p, String collection, Map<String,List<String>> fields, Map<String,String> identity)`. An empty identity, or a collection outside GenEntity, throws IllegalStateException before any call.
- `RowOutcome link(WritePermit p, TabDto.Link shape, String ownerId, String targetId)`, via LinkService.linkWith.
- `Optional<String> find(WritePermit p, String collection, Map<String,String> identity)`, via RecordService.findByIdentity.
- Every call re-checks `gate.requirePlannable(p.project())` as defence in depth.
- Exception mapping:
  - NOT_SENT for exactly AlmWriteValidator.RejectedException, AlmAccessPolicy.AccessDeniedException and GeneratorRefusedException. All three are thrown before any I/O (RecordService.create L131-133).
  - MAY_HAVE_COMMITTED for any other RuntimeException. This is conservative.
- WriteResponse mapping: COMMITTED to COMMITTED; UNKNOWN with verified and an id to VERIFIED_UNKNOWN; UNKNOWN without an id to UNRESOLVED_UNKNOWN; REJECTED to REJECTED.

**RecordService.findByIdentity**: `public Optional<String> findByIdentity(AlmProjectRef, String collection, Map<String,String> identity)` calls policy.checkRead and writableEntityOf, then singleIdWhere. Exactly one matching row returns its id; otherwise it returns empty.

**AlmEntityClient.pageAll**: `List<AlmEntity> pageAll(AlmProjectRef, String collection, AlmQuery base, int maxRows)`. It starts at startIndex 1 with pageSize 2000 and loops until a page comes back short (TotalResults counts only the page, AlmEntityPage L27-33). It throws past maxRows.

**ManifestLine** (sealed)
- `Header(String runId, long seed, String digest, String projectPseudonym, LocalDate dateAnchor, String planJson, Instant startedAt)`. It never holds the domain or project name.
- `Intent(int seq, String key, String collection, Instant at)`
- `Settled(int seq, String key, String collection, RowOutcome.Kind kind, String id, String outcome, boolean verified, boolean retried, String errorId, long elapsedMs, int requests, Instant at)`
- `Halted(String key, RowOutcome.Kind kind, String errorId, String detail)`
- `Finished(Instant at)`

**ManifestStore** (`@Component ManifestStore(GeneratorProperties)`)
- `Manifest create(Header h)`: RUN_EXISTS if the file is already there.
- `Optional<Manifest> open(String runId)`
- `List<Header> list()`
- `Manifest.append(ManifestLine)` writes one JSON line and then calls FileChannel.force(true).
- Reads tolerate a torn last line.

**GeneratorExecutor** (`final class GeneratorExecutor(GeneratorWriter)`)
- `RunProgress execute(WritePermit, ResolvedRun, ProjectContext, Manifest, Consumer<RunProgress>)`
- `RunProgress resume(WritePermit, ResolvedRun, ProjectContext, Manifest, Consumer<RunProgress>)`
- Row loop:
  1. Substitute each Ref with its settled id and each Root with rootIds. A missing dependency means halt.
  2. Append the Intent line.
  3. Make the single writer call.
  4. Append the Settled line.
  5. If the row is not `settled()`, append Halted and stop. No later row is sent.
- Resume:
  1. The header's pseudonym must equal `permit.project().pseudonym()`, else PROJECT_MISMATCH.
  2. The re-resolved digest must equal the header's digest, else PLAN_CHANGED.
  3. Rows already settled are loaded and skipped.
  4. For every other row in order (Intent-only, halted or never attempted), call writer.find(identity) FIRST. A hit appends Settled RECOVERED; a miss is sent exactly once.

**Records**
- `record Throughput(int rows, int requests, long p50Ms, long p95Ms, double rowsPerMinute, int verifiedUnknown, int retried)`
- `record RunProgress(String runId, State state /*RUNNING|HALTED|FINISHED|INTERRUPTED*/, int done, int total, String currentKey, Optional<Halted> halt, Throughput throughput)`

**Tests.** GeneratorWriterTest (Mockito services):
- A permit for a project that has since been removed from the allowlist gives verifyNoInteractions(records).
- Each exception class maps to its documented Kind.
- An IllegalArgumentException or a ReadFailedException maps to MAY_HAVE_COMMITTED, never NOT_SENT.
- Coverage UNKNOWN+verified+id maps to VERIFIED_UNKNOWN, and outcome 'UNKNOWN' is kept.
- An empty identity throws before any interaction.

GeneratorExecutorTest:
- InOrder: Intent is appended before create, which runs before Settled.
- A Ref is substituted with the parent's id.
- UNRESOLVED_UNKNOWN at row k sends no row after k, and Halted names k.
- REJECTED and NOT_SENT also halt.
- A coverage VERIFIED_UNKNOWN id flows downstream (AC12, plus the coverage rule).
- Each create call carries exactly one entity body (probe 29).

ResumeTest:
- A manifest truncated after an Intent line, where the find hits, gives RECOVERED with zero creates.
- When the find misses, there is exactly one create.
- A row whose Settled kind is MAY_HAVE_COMMITTED is find-first too.
- A changed seed or metadata fingerprint gives PLAN_CHANGED.
- A different project gives PROJECT_MISMATCH before any read.

ManifestStoreTest:
- Round-trip of every line type.
- The file contains the pseudonym and no domain or project strings.
- A torn last line is ignored.
- A refused permit creates no file (spec §2.3).

AlmEntityClientPagingTest: pages of 2000, 2000 and 5 rows give 4005 rows with startIndex values 1, 2001 and 4001.

RecordServiceTest: findByIdentity returns empty, the id, and empty for 0, 1 and 2 matching rows respectively.

**Live check.** GeneratorRunContractTest (-Pcontract, local BFF stopped, sandbox only, allowedProjects=@sandbox and executeEnabled=true in the test's properties only):
- (a) Seed 42: 1 test folder x 2 tests, 3 requirements, coverage density 0.67. The probe_state.py snapshot delta must equal the manifest exactly: +1 test-folder, +2 tests, +3 requirements and +2 requirement-coverages. Every named row must carry the run prefix, and every coverage row must be UNKNOWN+verified (probes 38/39).
- (b) Run a 12-row plan with a test hook that throws after row 5's Intent line, then resume. The delta must equal the plan, and a name filter per key must return exactly 1 row.
- (c) Throughput: 150 flat requirements. Record p50, p95, rows per minute, requests per row and the UNKNOWN rate in live-probe-log.md (masked).

Records are kept: cleanup-by-deletion for probes is retired. S4 uses these rows as its test data.

**Risks.** - Read-after-write visibility is UNVERIFIED. A find run immediately after a crashed 5xx could miss a committed row. Resume is operator-initiated, seconds to minutes later, and run (b) measures the gap.
- fsync on a OneDrive-synced folder may be slow or locked. On dev machines, point manifestDir outside OneDrive.
- Never run -Pcontract against a BFF that has a run in progress, because logout ends the shared authentication.
- Each row borrows one session, leaving 7 of the 8 for the UI.

### S4 - Cleanup: manifest replay and run-scoped prefix sweep, behind DeletionTicket

**Goal.** Ship the generator's own cleanup before breadth makes orphans harder to find. Replay deletes exactly the ids in a manifest's Settled lines, in reverse order. The sweep recovers a run whose manifest is lost: it filters by the run prefix on named collections and cascades to nameless children by foreign key. Both default to preview-only.

AC5: cleanup removes exactly what the run created. AC6: there is no bare-delete path, and this property is structural.

**Files.**

- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/cleanup/DeletionTicket.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/cleanup/GeneratorCleaner.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/cleanup/CleanupPreview.java + CleanupResult.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorWriter.java (delete(WritePermit, DeletionTicket), exists(WritePermit, collection, id))`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/generator/GeneratorIsGatedTest.java (`new DeletionTicket(` only under generator/cleanup)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/cleanup/GeneratorCleanerTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/contract/GeneratorCleanupContractTest.java (tagged contract)`

**Interfaces.**

public final class DeletionTicket { DeletionTicket(String collection, String id, Source source) /*package-private, generator.cleanup*/; enum Source { MANIFEST, SWEEP } accessors }

GeneratorWriter:
- RowOutcome delete(WritePermit p, DeletionTicket t). Calls RecordService.delete (L190), which already verifies an UNKNOWN delete by absence.
- boolean exists(WritePermit p, String collection, String id). An AlmEntityClient.page call filtered on id.

@Component final class GeneratorCleaner(GeneratorGate, GeneratorWriter, ManifestStore, AlmEntityClient, GeneratorProperties)

Manifest replay:
- CleanupPreview previewReplay(AlmProjectRef p, String runId)
- CleanupResult replay(WritePermit p, String runId)
- Rule 1: the header pseudonym must equal p.pseudonym().
- Rule 2: tickets are built from Settled lines whose kind is settled(), in reverse seq order.
- Rule 3: a REJECTED or UNRESOLVED delete counts as alreadyAbsent when exists() is false (a cascade got there first: coverage takes its test-config-coverage, a test takes its steps). If the row is still present, the replay stops.
- Rule 4: tombstones are appended to the same manifest.

Run-scoped sweep:
- CleanupPreview previewSweep(AlmProjectRef p, String runId)
- CleanupResult sweep(WritePermit p, String runId)
- runId is REQUIRED; there is no all-runs mode (spec §2.7).
- Named collections use pageAll(filterPrefix("name", runPrefix + "-")).
- A returned row whose name lacks the prefix is refused and reported, as a defensive check on wildcard semantics.
- Nameless children cascade only by foreign key into the swept ids, through filterAnyOf on numeric ids:
  - requirement-coverages by requirement-id
  - req-traces by from-req-id
  - defect-links by first-endpoint-id
  - step-parameters by parent-id ∈ test-parameters
  - test-parameters by parent-id ∈ tests
- {name[..]} is never queried on nameless collections, because that returns 404 (probes 28/38).
- Deletes run in reverse DAG order: links, step-parameters, test-parameters, design-steps, tests, test-folders, requirements (deepest first), milestones, release-cycles, releases, release-folders.

record CleanupResult(String runId, int planned, int deleted, int alreadyAbsent, Optional<String> stoppedAt, List<String> refused)

No method accepts a free-form id list.

**Tests.** GeneratorCleanerTest:
- Replay order is the exact reverse of the Settled seq.
- A coverage delete that 500s and then verifies absent continues.
- A REJECTED delete whose row is still present stops the run.
- A second replay is idempotent: every row comes back alreadyAbsent.
- The sweep refuses a blank runId.
- The sweep issues no {name[..]} on the nameless collections.
- Cascade ids come only from swept parents.
- A preview calls the writer's delete zero times.
- A non-allowlisted project or a PROJECT_MISMATCH makes zero calls.

Reflection: DeletionTicket has no public constructor.

**Live check.** GeneratorCleanupContractTest (-Pcontract, local BFF stopped, sandbox only):
1. Replay S3's run (a). The probe_state.py delta for that run's collections must return to the pre-run baseline.
2. Take S3's run (b), delete its manifest file, and sweep that runId. The delta must again return to baseline.
3. Before either step, seed one ALTALM-GEN-<otherrunid> row, and assert it and all pre-existing ALTALM-* probe rows survive.
4. Check test-config-coverage for any residue left by the run's tests. This settles the UNVERIFIED cascade (LinkService L45-50).

**Risks.** - The sweep depends on probe 42(b)'s wildcard result. If '*' is not a wildcard, fall back to pageAll over the collection with a client-side prefix filter: slower, but correct.
- Test-configs auto-created for each test are not in the manifest. Deleting the test is expected to cascade to them; that is UNVERIFIED, so check the delta.
- Cleanup-by-deletion is retired for probe records, but it is a required generator feature. It is used only here and in the end-to-end checks.

### S5 - HTTP API: config, preview, async single run, status, resume, cleanup

**Goal.** Expose the engine at /api/generator with the same gates:
- Every refusal is synchronous, so it comes back as the HTTP response rather than failing in the background.
- One run at a time per BFF, on a single-thread executor.
- Progress can be polled.
- A restart mid-run reports INTERRUPTED and the run stays resumable.
- The routing guard sees every write route.

**Files.**

- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorService.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/api/GeneratorController.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/api/GeneratorDto.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/api/GeneratorControllerTest.java (@WebMvcTest from org.springframework.boot.webmvc.test.autoconfigure, @MockitoBean)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/GeneratorServiceTest.java`

**Interfaces.**

**GeneratorService** (`@Service final class GeneratorService(GeneratorGate gate, GeneratorWriter writer /*CONCRETE field*/, ProjectContextLoader contexts, PlanResolver resolver, PreviewRenderer previews, AlmWriteValidator validator, ManifestStore manifests, GeneratorCleaner cleaner)`)
- The concrete GeneratorWriter field matters for ApiIsReadOnlyTest.reachesWriteClient, which walks declared field types up to depth 3. The path is Controller → GeneratorService (1) → GeneratorWriter (2) → RecordService (3) → field AlmWriteClient.
- `GeneratorDto.Config config(AlmProjectRef p)` returns `{plannable, executable, refusal, prefix, maxRowsPerRun}`.
- `DryRunPreview preview(GenerationPlan)` mints a runId and stamps dateAnchor.
- `String start(GenerationPlan plan, String runId, String previewedDigest)` runs gate.permit, which reloads the context, re-resolves and compares digests. It then checks RUN_IN_PROGRESS, creates the manifest and submits the run to `Executors.newSingleThreadExecutor()`.
- `RunProgress status(String runId)`: falls back to the manifest. A manifest with no Halted or Finished line and no live task reports INTERRUPTED.
- `RunProgress resume(AlmProjectRef p, String runId)`.
- `CleanupPreview/CleanupResult cleanup(AlmProjectRef p, String runId, Mode mode, boolean execute)`, where Mode is REPLAY or SWEEP.
- `@PreDestroy` stops after the current row settles and appends Halted. The run can be resumed.

**GeneratorController** (`@RestController @RequestMapping("/api/generator") class GeneratorController(GeneratorService service)`)
- `GET /config?domain=&project=`
- `POST /preview` with a GenerationPlan body. Only GETs reach ALM downstream.
- `POST /runs` with body `GeneratorDto.StartRequest(GenerationPlan plan, String runId, String previewedDigest)`. Returns 202 `{runId}`.
- `GET /runs/{runId}` returns RunProgress.
- `POST /runs/{runId}/resume?domain=&project=` returns 202.
- `POST /runs/{runId}/cleanup?domain=&project=` with body `{mode, execute}`.
- Error handlers are per controller and mirror RecordController L326-357 plus client.ts toApiError L230-282:
  - GeneratorRefusedException with NOT_ALLOWLISTED, NOT_ENROLLED, NON_SANDBOX, EXECUTE_DISABLED or PROJECT_MISMATCH → 403 `{error:'access-denied', detail:'<CODE>: ...'}`
  - PLAN_INVALID, MISSING_SEED or PLAN_CHANGED → 400 `{error:'bad-request', detail}`
  - RUN_IN_PROGRESS or RUN_EXISTS → 409 `{error:'run-in-progress', detail}`
  - METADATA_UNAVAILABLE, ROOT_UNRESOLVED or ReadFailedException → 503 `{error:'alm-unavailable', almStatus}`
  - AccessDeniedException → 403
  - IllegalArgumentException → 400
- RequestOriginGuard (L84-183) already covers every POST.

**Tests.** GeneratorControllerTest:
- A preview for a non-allowlisted project returns 403 with detail starting NOT_ALLOWLISTED, and the service is never asked to load metadata.
- Start with executeEnabled=false returns 403 EXECUTE_DISABLED.
- A stale digest returns 400 PLAN_CHANGED.
- A second start returns 409.
- A cross-site POST /api/generator/runs returns 403 cross-site-request.
- Each error body matches what toApiError recognises.

ApiIsReadOnlyTest passes unmodified with GeneratorController present. To confirm it guards both ways, temporarily change GeneratorService's field to an interface type: the test must go red. Revert afterwards.

GeneratorServiceTest:
- start returns before execution begins.
- Status moves RUNNING → FINISHED.
- A manifest with no terminal line reports INTERRUPTED.
- Shutdown mid-run leaves HALTED with the manifest intact.

**Live check.** Run the BFF locally, with the sandbox allowlisted and executeEnabled=true in the git-ignored local properties only. The contract suite must NOT be running.
- curl POST /api/generator/preview twice with the same plan and seed: the rows and digest are identical, apart from the freshly minted runId.
- POST /runs with that runId and digest, then poll GET /runs/{id} until FINISHED.
- Filter the SPA Requirements grid by ALTALM-GEN-<runid>: the rows appear.
- POST /runs/{id}/cleanup with mode REPLAY and execute=true: the probe_state.py delta returns to baseline.
- POST /preview for another enrolled project: 403 NOT_ALLOWLISTED, and the BFF log shows zero ALM requests for that call.

**Risks.** - The office LAN has no login, so anyone who can reach the BFF can POST /runs. The real guards are the server-side gates (empty allowlist, sandbox-only and execute switches) plus the digest echo. Allowlist and execute settings belong in git-ignored local config, never in tracked config.
- The in-memory progress map is lost on restart. Status falls back to the manifest.
- Wrapping the writer one level deeper would make ApiIsReadOnlyTest fail. That is the guard working, and the failure is loud.

### S6 - Breadth A: release branch, requirement hierarchy, req-traces, milestones (probe 43 first)

**Goal.** Widen the DAG with:
- the release branch: release-folder (optional), then release, then release-cycle and milestone, with dates strictly inside the parent window;
- a requirement tree with depth and fanout;
- directed, acyclic req-traces;
- optional target-rel/target-rcyc as a post-create PUT, off by default.

Milestones become writable through a write-only allowlist, and only after probe 43 has sent them in AlmEntityBody's own field order.

**Files.**

- `NEW scripts/probe/probe-gen-release-branch.py (probe 43, sandbox, snapshot-diff attributed, records kept) + EDIT docs/research/live-probe-log.md`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/AlmCollections.java (NEW private WRITE_ONLY_ENTITY_OF = {milestones->milestone}; NEW public static Optional<String> writeOnlyEntityOf(String))`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/RecordService.java (WRITABLE_COLLECTIONS L54-61 + milestones; writableEntityOf L248-259 consults writeOnlyEntityOf when isKnown is false)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmEntityBody.java (ONLY if probe 43 shows the canonical order fails: an explicit per-entity order)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/GenEntity.java (+ RELEASE_FOLDER RFLD, RELEASE REL, RELEASE_CYCLE CYC, MILESTONE MS, REQ_TRACE, REQ_TARGET)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/GenerationPlan.java, PlanResolver.java`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/DateWindows.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/ProjectContextLoader.java (release-folders root; req-trace shape)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/cleanup/GeneratorCleaner.java (cascade for req-traces, milestone order)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/plan/DateWindowsTest.java`
- `EDIT PlanResolverTest, PlanInvariantsTest, golden-s6.json`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/api/RecordServiceTest.java + an AlmCollections test`

**Interfaces.**

**AlmCollections**
- `public static Optional<String> writeOnlyEntityOf(String collection)`
- isModule, entityOf, isKnown, readCollectionOf and relatedCollectionOf are all UNCHANGED. As a result there is no grid (GridService L333 uses entityOf), no tab (readCollectionOf L89-92), no attachment route (isModule) and no rail entry for milestones.

**Plan options**
- Counts += `int releaseFolders, int releases, int cyclesPerRelease, int milestonesPerRelease, int requirementDepth, int requirementFanout`
- Density += `double tracesPerRequirement`
- Options += `String containerTypeId /*validated: must exist in requirementTypes, typically has-direct-coverage=N*/, boolean targetRelCycle=false`

**DateWindows**
- `final class DateWindows { record Window(LocalDate start, LocalDate end); static Window release(SplitMix64 r, LocalDate anchor); static Window strictlyInside(SplitMix64 r, Window parent) /*start>parent.start && end<parent.end, needs >=3 days*/ }`
- Dates are formatted `uuuu-MM-dd`.

**Node bodies**, in the order AlmEntityBody will emit them, with identity {name, parent-id} for each:
- RELEASE_FOLDER {name, parent-id=releaseRoot}
- RELEASE {name, parent-id=<rfld|releaseRoot>, start-date, end-date}
- RELEASE_CYCLE {name, parent-id=<rel>, start-date, end-date}
- MILESTONE {name, parent-id=<rel>, start-date, end-date}
- REQUIREMENT {name, parent-id=<req|Root requirements>, type-id}: internal nodes take containerTypeId, leaves take a hasDirectCoverage=Y type, and only leaves are coverage targets.

**REQ_TRACE**
- The shape is `links.shapeFor(p, "requirements", "req-traces", "requirements", "from-req-id")`.
- Edges go only from a lower key to a higher key: no self edge, no reverse pair, and therefore acyclic.
- Identity is {from-req-id, to-req-id}.

**REQ_TARGET** (only when the option is on)
- `records.update(p, "requirements", id, {target-rel:[relIds], target-rcyc:[cycIds]}, Map.of())` runs after the branch settles.
- It goes into the manifest as its own entry and is skipped by cleanup.
- GeneratorWriter gains `RowOutcome update(WritePermit, String collection, String id, Map<String,List<String>> fields)`.

**Tests.** PlanInvariantsTest:
- Every cycle and milestone window lies strictly inside its release.
- No parent-id is -1.
- Tree depth is at most the plan's depth.
- The trace graph is acyclic, with no (a,b)/(b,a) pair and no (a,a).
- Only leaves are coverage targets.

DateWindowsTest: a property test over 1000 seeds.

Allowlist tests:
- RecordService accepts milestones and passes the entity 'milestone' to the validator.
- AlmCollections.isModule('milestones') and isKnown('milestones') are false, readCollectionOf('milestone') is empty, and entityOf('milestones') throws.
- ModuleServiceTest is unchanged and green.

GeneratorExecutorTest: a halt on a REJECTED release-cycle means no milestone under that release is attempted.

The golden file is updated.

**Live check.** Probe 43 (sandbox, before any code depends on it; outcomes and error titles go to live-probe-log.md):
- (1) POST release-cycles and POST milestones with bodies in exactly AlmEntityBody order.
- (2) A milestone outside the release window: is it refused, and does the 500 commit anything?
- (3) A cycle exactly on the release bounds.
- (4) A child requirement under each has-direct-coverage=N type.
- (5) A req-trace B→A after A→B, and a self-trace: refused, and does it commit anything?
The resolver is adjusted to whatever these show.

Then a contract run (local BFF stopped): 1 release folder, 2 releases x 2 cycles x 1 milestone, and a depth-3 / fanout-2 tree with trace density 0.3.
- The probe_state.py delta equals the manifest.
- Every release-cycle settles with no date 500s.
- Replay cleanup returns the delta to baseline.

**Risks.** - Milestones also become creatable through the generic POST /api/records/milestones, a deliberate and probe-verified widening flagged in the open questions. No read surface appears.
- If probe 43 shows that AlmEntityBody's order fails for milestone or release-cycle, add a per-entity explicit order to AlmEntityBody rather than special-casing it in the generator.
- The intermittent no-commit 500 on release-folders (probe 33) gives unresolved UNKNOWN and a halt. Resume handles it with find-first, then create.
- Children under non-container requirement types are UNVERIFIED until 43(4) answers.

### S7 - Breadth B: design-steps, test-parameters, step-parameters, defects, defect-links (probe 44 first)

**Goal.** Complete the P4a DAG:
- design-steps with HTML memo description and expected text, and no <<<tokens>>> (those are P5);
- test-parameters through ParameterService (Route A);
- step-parameters behind a toggle, made writable only after probe 44;
- defects with a real detected-by user and list-sampled lookups;
- defect-links to this run's defects, requirements and tests, with defect↔defect pairs unordered.

**Files.**

- `NEW scripts/probe/probe-gen-test-chain.py (probe 44, sandbox) + EDIT docs/research/live-probe-log.md`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/AlmCollections.java (WRITE_ONLY_ENTITY_OF + step-parameters->step-parameter)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/RecordService.java (WRITABLE_COLLECTIONS + step-parameters)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmEntityBody.java (ONLY if probe 44 shows the canonical step-parameter order fails)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/write/AlmKnownRefusals.java (ONLY with probe 44 re-read evidence: '^These requirements are already traced', '^Duplicate coverage', '^These entities are already linked')`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/AlmUser.java + AlmUserParser.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/AlmMetadataClient.java (fetchUsers -> customization/users)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/alm/metadata/AlmMetadataCatalog.java (usersStrict, cached per project, cleared by invalidate)`
- `NEW tests/fixtures/customization-users.json (from probe 42(d), usernames masked)`
- `NEW bff/src/main/java/ai/surgeone/altalm/bff/generator/plan/HtmlText.java + TextCorpus.java + FieldStrategies.java`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/GenEntity.java (+ DESIGN_STEP STEP, TEST_PARAMETER PARAM, STEP_PARAMETER, DEFECT DEF, DEFECT_LINK)`
- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/generator/GeneratorWriter.java (createParameter via ParameterService)`
- `EDIT PlanResolver, ProjectContextLoader (users, listsStrict, defect-link shapes), GeneratorCleaner (cascades)`
- `EDIT docs/plan/data-generator-spec.md (AC13 rewritten per probe 44)`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/generator/plan/HtmlTextTest.java, FieldStrategiesTest.java`
- `NEW bff/src/test/java/ai/surgeone/altalm/bff/alm/metadata/AlmUserParserTest.java`
- `EDIT PlanResolverTest, PlanInvariantsTest, golden-s7.json`

**Interfaces.**

**Plan options**
- Counts += `int designStepsPerTest, int parametersPerTest, int defects`
- Density += `double stepParameterDensity, double defectLinkDensity`
- Options += `boolean stepParameters=false, List<String> defectLookupFields=[severity, priority]`. Each lookup field is checked against metadata at preview, and anything that is not a LOOKUP_LIST becomes PLAN_INVALID.

**HtmlText**: `static String paragraphs(List<String> plain)` returns `<html><body><p>..</p></body></html>`. It entity-encodes `& < > "`, never emits a newline, and never emits a raw `<<<`.

**FieldStrategies**
- `Optional<String> lookup(FieldDescriptor f, Map<Integer,AlmList> lists, SplitMix64 r)` returns a value only when `f.choiceSource()==LIST` and the list is non-empty. Otherwise the field is OMITTED, never invented.
- `String user(List<AlmUser> sortedUsers, SplitMix64 r)`
- `String date(LocalDate anchor, SplitMix64 r, int backDays)`

**AlmUser and the users read**: `record AlmUser(String name, String fullName)` with a masked toString. `List<AlmUser> usersStrict(AlmProjectRef)`; an empty result refuses METADATA_UNAVAILABLE.

**Nodes**
- DESIGN_STEP {name=ALTALM-GEN-<run>-STEP-nnn, parent-id=<test>, description, expected}. Identity {name, parent-id}.
- TEST_PARAMETER via `writer.createParameter(permit, testId, name=ALTALM-GEN-<run>-PARAM-nnn, description, defaultValue)`, which calls `ParameterService.create` (L52). That method builds the probe-verified `ref-count=0` body with identity {parent-id, name}. Names are unique per test ignoring case, by construction (probe 41).
- STEP_PARAMETER (toggle on) {used-by-owner-type, used-by-owner-id=<design-step>, parent-id=<test-parameter>, actual-value}. Identity {parent-id, used-by-owner-id}.
- DEFECT {name, detected-by=user, creation-time=date, severity/priority from their lists}. status is NOT set, because a non-New status is UNVERIFIED. Identity is {name} ONLY: defects have no parent-id. The defect types endpoint is never called.
- DEFECT_LINK via `links.shapeFor(p, "defects", "defect-links", target ∈ {defects, requirements, tests}, null)`. Identity is ownerField, targetField and shape.fixed. defect↔defect pairs are normalised to (minKey, maxKey). test-set and test-config endpoints are excluded, because P4a creates neither.

**Tests.** HtmlTextTest:
- '<<<x>>>' is encoded to &lt;&lt;&lt;x&gt;&gt;&gt;.
- Output always starts with <html><body>.
- A design-step node passes AlmWriteValidator.validate against the fixture metadata with no plain-text-memo problem.

FieldStrategiesTest:
- A lookup value always satisfies AlmList.permits.
- An empty list or listId=0 means the field is omitted.
- User choice is deterministic regardless of the order ALM returns users in.

AlmUserParserTest: runs over the masked fixture.

PlanInvariantsTest:
- No defect-link pair appears in either direction twice.
- Every link endpoint is a node from this run.
- Parameter names are unique per test, ignoring case.
- Step-parameters reference only parameters of their own test, and are absent when the toggle is off.

GeneratorWriterTest: TEST_PARAMETER goes through ParameterService and never through records.create.

Loader: usersStrict failing gives METADATA_UNAVAILABLE at preview, with no write.

If AlmKnownRefusals entries land, each gets a test case citing probe 44.

**Live check.** Probe 44 runs on the sandbox before any code depends on it:
1. POST step-parameters in AlmEntityBody's canonical order (used-by-owner-id, parent-id, used-by-owner-type, actual-value) against a Route-A-only parameter whose step carries no token. This is the case every P4a row hits. If it fails, retry in probe 9's order, to separate a field-order failure from a token dependency.
2. Q49: POST an identical defect-link, req-trace and coverage a second time. Re-read each collection, filtered on the tuple, to see whether the duplicate committed anything.
3. Post a defect↔defect B→A link after A→B.
4. DELETE a design-step that a step-parameter references. Expect a 500 (probe 9.8).

Then a contract run (local BFF stopped):
- 2 tests x 3 steps x 2 params, step-parameter density 0.5, 4 defects, link density 0.5.
- The probe_state.py delta equals the manifest.
- Every defect has detected-by set to a project user.
- Every step-parameter round-trips its actual-value. This is the rewritten AC13; ref-count is NOT asserted.
- Replay cleanup returns the delta to baseline.

**Risks.** - If probe 44(1) fails in both orders, step-parameters stay off in P4a and move to P5, which has Route-B tokens. The spec says so.
- On the sandbox, every UsersList value resolves to the single project user, so AC9's realism criterion is not met. User seeding is out of scope.
- Adding duplicate-link entries to AlmKnownRefusals without re-read evidence would be fabrication. In-run deduplication already makes those refusals unreachable except on a resume re-send, and find-first runs before any re-send.
- The JSON shape of customization/users rests on probe 42(d). If it is XML-only, fall back to the single caller identity from /v2/rest/is-authenticated, and record that shape as UNVERIFIED.

### S8 - SPA Generator panel: rail entry, plan form, preview, gated Run, polled progress, resume/cleanup

**Goal.** Give operators a panel for the whole cycle: author a plan, preview it, and run it only when the server says executable and with the previewed digest. Watch progress, resume a halted run, or clean it up.

Two constraints hold throughout:
- No fake collection is added to any allowlist.
- The panel never consults Project.writable.

The slice closes P4a with one full run and its cleanup, performed from Firefox.

**Files.**

- `EDIT bff/src/main/java/ai/surgeone/altalm/bff/api/ModuleService.java (new 'Tools' group; generator Item built directly, bypassing item() L88-97; public static final Set<String> PANELS = Set.of("generator"))`
- `EDIT bff/src/test/java/ai/surgeone/altalm/bff/api/ModuleServiceTest.java (L29-41 exempts only PANELS keys; new: PANELS keys fail AlmCollections.isKnown)`
- `EDIT spa/src/api/client.ts (private apiPost<T> reusing toApiError L230-282; generator types and fetchers)`
- `EDIT spa/src/shell/ModuleRail.tsx (target = item.collection || item.key at L90-91, L100)`
- `EDIT spa/src/App.tsx (panel state beside collection; rail rendered=[...MODULES,'generator'] and onSelect handling 'generator' before isCollection at L770-778; swap .app-subbar and panes L657-943; URL ?module=generator L158-160/L348-357; NavPoint.panel L126-137; clear panel on project switch L288-304)`
- `NEW spa/src/generator/GeneratorPanel.tsx, PlanForm.tsx, PreviewView.tsx, RunProgress.tsx, useRunPolling.ts, GeneratorPanel.css`
- `NEW spa/src/generator/GeneratorPanel.test.tsx, spa/src/shell/ModuleRail.test.tsx, spa/src/api/generatorClient.test.ts`

**Interfaces.**

BFF: `new ModuleDto.Item("generator", "Record Generator", "", ModuleDto.Reach.READABLE, "")` sits in `Group("Tools")`. No new Reach value is added, because a new one would make ModuleRail render `BADGE[undefined]`.

client.ts types:
- `GeneratorConfig = {plannable:boolean; executable:boolean; refusal:string|null; prefix:string; maxRowsPerRun:number}`
- `GenerationPlan`, mirroring the Java record
- `DryRunPreview`
- `RunProgress = {runId; state:'RUNNING'|'HALTED'|'FINISHED'|'INTERRUPTED'; done; total; currentKey; halt:{key;kind;errorId;detail}|null; throughput}`

client.ts functions:
- `async function apiPost<T>(path: string, body: unknown): Promise<T>` stays private.
- Exported: `fetchGeneratorConfig(project)`, `previewGeneration(plan)`, `startGeneration(plan, runId, previewedDigest)`, `fetchGenerationRun(runId)`, `resumeGeneration(project, runId)`, `cleanupGeneration(project, runId, mode, execute)`.
- startGeneration, resumeGeneration and an executing cleanup report a network failure as NOT retryable, matching apiWrite: a started run may already have written.

`GeneratorPanel({project}: {project: Project})` renders Run ONLY when all three hold:
- config.executable;
- a preview exists for the current form state, and editing the form discards it;
- the preview has zero problems.

A HALTED or INTERRUPTED run renders in the 'unknown' tone with Resume and Clean up, and never Retry. Status is announced in a role="status" live region. Styling uses only the index.css tokens (--success, --warning, --text-muted), never RecordEditor.css's undefined --ok/--warn fallbacks.

`useRunPolling(runId): RunProgress | null` polls every 1s while RUNNING, stops on a terminal state or on unmount, and backs off on network errors.

In App.tsx, `const [panel, setPanel] = useState<'generator'|null>`. Selecting any collection clears the panel.

**Tests.** ModuleRail.test.tsx is the first test for the rail:
- With /api/modules stubbed, the generator entry is a button.
- Clicking it calls onSelect('generator').
- BUILDABLE entries still show 'not yet'.

GeneratorPanel.test.tsx uses vitest and jsdom with no jest-dom: assert with `.not.toBeNull()` and `getAttribute`, and call cleanup and vi.unstubAllGlobals in afterEach.
- executable=false: no Run button, and the refusal text is shown, even when project.writable is true.
- The preview renders sample fields in wire order.
- Editing the form after a preview removes Run.
- The POST /runs body carries runId and previewedDigest.
- HALTED shows Resume and Clean up, and no 'Retry' text appears.
- Polling stops at FINISHED (vi.useFakeTimers).

generatorClient.test.ts:
- A 403 `{error:'access-denied'}` becomes ApiError kind access-denied.
- A preview returning 2xx without `outcome` does not throw; this is why it does not use apiWrite.
- A network failure on start is not retryable.

ModuleServiceTest: the PANELS exemption is the only exemption.

**Live check.** Run the BFF serving the built SPA, with only the sandbox allowlisted and executeEnabled=true set locally. Use the Firefox agents profile (Marionette :2828, --connectExisting).
1. Open ?module=generator. Choose another enrolled project and confirm the refusal shows with no Run control.
2. Back on the sandbox, preview a default plan of about 60 rows covering the full P4a DAG. Confirm the sample requirement reads name, parent-id, type-id.
3. Run it and watch the progress reach FINISHED.
4. Spot-check the Requirements and Testing modules: the ALTALM-GEN-<runid> rows are there, the Coverage tab is filled, and the defect links are visible.
5. Use 'Clean up this run' with REPLAY, then a sweep in preview mode. Expect 0 survivors and a probe_state.py delta back at baseline.
6. Check that light and dark themes both render.

Record the rows per minute and any UNKNOWN rows in live-probe-log.md and SESSION-STATE.md.

**Risks.** - App.tsx's effect ordering is fragile: the StrictMode previous-value compare at L284-293 and the scope restore at L378-386. Keep panel state separate from collection, and clear the selection and `creating` explicitly.
- Never add 'generator' to AlmCollections.ENTITY_OF or to App's COLLECTIONS. The first is interpolated into URLs as a security allowlist; the second would make DataGrid call /api/grid/generator.
- With a login-less LAN, the browser gate is cosmetic. The office deployment should keep executeEnabled=false unless the user decides otherwise.
- Run builds and npm test one at a time, never concurrently: concurrent builds have exhausted this machine's memory.

## Decisions

- Start from mvp-first, the highest-scoring plan and the only one with no judged fatal flaw. Reorder it so the shared write-path fixes come first: they are small, they also fix real SPA bugs, and they make the generator's outcome labels honest from its first row.
- The generator writes only through RecordService, LinkService and ParameterService, and only GeneratorWriter holds those services. Every write method takes a WritePermit whose constructor is package-private and that only GeneratorGate mints (a risk-first idea). Every delete takes a DeletionTicket that only generator.cleanup can mint (a test-first idea). GeneratorIsGatedTest enforces all of this by source and reflection scan. 'Dry-run cannot write' and 'no bare deletion path' (AC6) then hold by structure, not by convention.
- Four server-side gates, all checked before any ALM call (reads included): the generator allowlist (empty by default, with '@sandbox' as a symbolic entry), enrolment via policy.isWritable, allowNonSandbox=false, and executeEnabled=false. Enrolment alone grants write to 9 of 9 projects, the office LAN has no login, and CLAUDE.md still says automated writes go to the sandbox only. This makes AC1 a verifyNoInteractions assertion.
- A run must echo the runId and digest that the preview produced. The digest covers the resolved rows plus a metadata fingerprint, and each preview invalidates the catalog first. The operator therefore executes exactly what they previewed, and a customization change between preview and run is refused as PLAN_CHANGED instead of failing mid-run.
- Test subtype-id is a plan option, defaulting to MANUAL (the literal probe 4 verified). It is validated against typesStrict(test) only when that list is non-empty. AlmEntityType.java:9-11 documents an empty test-types list, and both risk-first and test-first would have refused every plan on it. Probe 42(a) settles the conflict with api-ref L609.
- AlmWriteClient.verify treats a finder that throws as 'still UNKNOWN'. RecordService.create runs its verify read after the POST (L137-139), and singleIdWhere catches only UnsupportedOperationException (L367). All three plans mislabelled the read failure that can escape there. The generator also maps only the three exception types known to precede any I/O to NOT_SENT; everything else becomes MAY_HAVE_COMMITTED.
- Every row without a settled id halts the run, and resume runs find-by-identity before re-sending any such row, whatever its label. There is no automatic retry inside a run. Read-after-write visibility is UNVERIFIED, so an immediate 'verified absent, retry' could duplicate rows. Find-first on resume also makes any residual mislabel harmless.
- A row is settled when it has an id and its outcome is COMMITTED, VERIFIED_UNKNOWN or RECOVERED. Coverage always answers 5xx and commits (probes 38/39). The manifest still records outcome UNKNOWN honestly.
- Transport failures become UNKNOWN inside AlmWriteClient, conservatively, connect failures included. The AlmWriteOutcome javadoc already promises this, the SPA benefits, and splitting by JDK exception type would rest on UNVERIFIED classification. A connect failure costs one verify GET.
- A 401 drops the session through a new AlmSessionPool.drop that never calls logout. The existing discard (L126-133) calls closer=auth::logout, and per probe 13 that ends the shared authentication. Nothing auto-retries after a 401: that a 401 commits nothing is verified only for the XSRF case.
- The probe-9 missing-field retry resolves physical names against the target project's catalog, not policy.sandbox() (AlmConfiguration L239-242).
- Milestones and step-parameters go in a WRITE_ONLY_ENTITY_OF that only RecordService.writableEntityOf consults. They do not go in ENTITY_OF (that would open a grid, attachments and module links), in RELATED_COLLECTION_OF (readCollectionOf L89-92 would add tabs), or in entityOf (GridService L333 would open a read). Each enters only after a probe has sent it in AlmEntityBody's order, because field order is load-bearing.
- Identity is explicit for every node. Named nodes use {name, parent-id}; defects use {name} only, since defects have no parent-id. Link rows use shape.ownerField/targetField plus fixed. Step-parameters use {parent-id, used-by-owner-id}. Test-parameters use ParameterService's {parent-id, name}. RecordService's whole-collection name-only default never applies to generator rows.
- Link shapes are chosen by LinkService.shapeFor, which matches TabDto.Table.targetCollection (TabDto.java:46) plus ownerField. Requirements have two req-trace tables (from and to), so a key on link collection plus far entity alone is ambiguous. Zero or several matches throw rather than guess.
- Every link endpoint is a record created in the same run, and the resolver deduplicates tuples (defect↔defect unordered, no reversed traces). The duplicate-link 500 that verifies as a pre-existing row can therefore only ever find this run's own row, so cleanup can never delete another team's record.
- Provenance names use the form ALTALM-GEN-<6-hex runid>-<CODE>-<nnn> and contain only [A-Za-z0-9-], design-steps and test-parameters included. AlmQuery.filter never throws on them, '*' is never a literal, AC4 gains its missing entities, and a prefix override must still start with ALTALM-.
- The PRNG is a hand-rolled SplitMix64 with label-forked streams, and model lists are sorted at load. Output is byte-identical across JDKs, and adding draws for one entity does not reshuffle the others, so golden diffs stay reviewable.
- The manifest is write-ahead: an Intent line is fsynced before each POST and a Settled line after it. It holds the project pseudonym, never the name. Resume and cleanup take the project explicitly and must match the pseudonym. This pins the crash window exactly and keeps other teams' project names off disk (a risk-first idea, with its pseudonym gap fixed).
- Cleanup ships in S4, before breadth. The sweep is per-run only and cascades to nameless children by foreign key only, because {name[..]} returns 404 on nameless collections (probes 28/38) and spec §2.7 forbids a delete-everything mode.
- GeneratorService holds the concrete GeneratorWriter field, so ApiIsReadOnlyTest.reachesWriteClient (L136-151, depth bound 3) reaches AlmWriteClient through Controller, GeneratorService, GeneratorWriter, RecordService. An interface-typed field would hide the path.
- Execution is sequential: one run per BFF on a single-thread executor, holding at most one pool session. There is one shared API key, the 8-session pool is shared with the UI, and concurrent writes into one tree are UNVERIFIED (spec §3).
- Excluded from P4a: user seeding (a tenant-wide Site Admin write), <<<token>>> step text (deferred to P5 by implementation-plan L558-560, with the spec §6 MUST amended), and defect-links to test-sets or test-configs (P4a creates neither). target-rel/target-rcyc is an option that defaults to off, even though probe 33 verified the PUT.
- The SPA panel is a rail entry with an explicit ModuleService.PANELS exemption. No new Reach value, no addition to ENTITY_OF or App COLLECTIONS, and Run never consults Project.writable.

## Open questions

- Where do real non-sandbox allowlist entries live, if ever? The plan ships an empty default and supports '@sandbox'. Should real names go only in the git-ignored Secrets/local.properties? And should allowNonSandbox ever be true, given that the other 8 enrolled projects are other teams' live data?
- Should the office-LAN deployment ever set alt-alm.generator.execute-enabled=true? With no login, anyone who can reach the BFF could run or clean up generator runs against an allowlisted project.
- User seeding (POST /qcbin/v2/sa/api/site-users plus project users) is a tenant-wide write with only one seat (Q44). Confirm it is out of P4a, which means AC9's UsersList realism is not met because every value is the existing project user.
- Adding milestones (and, after probe 44, step-parameters) to RecordService.WRITABLE_COLLECTIONS also makes them creatable through the generic POST /api/records route, though not browsable. Is that acceptable, or should the write-only entries be reachable only from the generator?
- If probe 44 shows POST step-parameters fails against a Route-A-only parameter, should step-parameters drop out of P4a, or should P4a pull in the entity-encoded <<<name>>> token (Route B) from P5?
- Is the rewritten AC13 acceptable? It now asserts that step-parameter rows round-trip their actual-value and that the default-value PUT reads back, and drops the ref-count-equals-step-parameter-count clause, which the probe 9 fixture contradicts.
- Should the duplicate-link 500s go into AlmKnownRefusals as REJECTED once probe 44 confirms they commit nothing? That also changes what the SPA shows when someone links an already-linked record: today it shows UNKNOWN verified against the existing row.
- Should the test subtype default 'MANUAL' (a literal, since the test types endpoint may be empty) be accepted under ADR 0005, or should the plan require the operator to supply it every time?
- What should the manifest retention be in generator-runs/? Should CLEANED runs be pruned? Pruning loses the precise-cleanup record if a later sweep is needed.
- What should maxRowsPerRun default to once S3's throughput run reports rows per minute? The plan starts at 500.
