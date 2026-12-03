package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * ALM's Dashboard View, read over REST (probe 65). READ-ONLY.
 *
 * <p>A dashboard page is a grid of analysis items: {@code dashboard-pages/{id}/items} names each cell's
 * {@code analysis-item-id} and its row, column, width and height. What a cell shows is that analysis item, drawn by
 * {@link AnalysisGraphService} exactly as the Analysis View draws it - so a page can show only what Alt-ALM can
 * draw, and every other cell says why not.
 *
 * <p>⚠️ Probe 62 recorded page content as "not on any REST path tried". It had tried {@code dashboard-page-items},
 * the entity's own collection name; the page's {@code items} sub-resource was never tried.
 */
@Service
public class DashboardService {

    /** More than this is not a tree anyone browses, and refusing beats half-reading it. */
    static final int MAX_ROWS = 2000;

    /** Analysis items looked up per request when naming a page's cells. */
    static final int LOOKUP_CHUNK = 50;

    public record Page(String id, String name, String title, String parentId, boolean isPublic, String owner,
                       String lastModified) {
    }

    /** The folders reuse the Analysis View's shape: the same Public/Private roots by logical name (probe 65). */
    public record Tree(List<AnalysisService.Folder> folders, List<Page> pages) {
    }

    /**
     * One cell of a page's grid, 0-based like ALM's {@code position-row}/{@code position-column}. {@code name} and
     * {@code subType} are null when the analysis item it names cannot be read - deleted, or someone's private item.
     */
    public record Cell(String id, String analysisItemId, int row, int column, int width, int height, String name,
                       String subType) {
    }

    public record PageDetail(Page page, String description, List<Cell> cells) {
    }

    private final AlmEntityClient entities;

    public DashboardService(AlmEntityClient entities) {
        this.entities = entities;
    }

    public Tree tree(AlmProjectRef project) {
        List<AnalysisService.Folder> folders = entities.pageAll(project, "dashboard-folders",
                        AlmQuery.none().fields("id", "name", "parent-id", "public", "owner", "logical-name"),
                        MAX_ROWS)
                .stream()
                .map(f -> new AnalysisService.Folder(v(f, "id"), v(f, "name"), v(f, "parent-id"), yes(f, "public"),
                        v(f, "owner"), v(f, "logical-name")))
                .toList();
        List<Page> pages = entities.pageAll(project, "dashboard-pages", AlmQuery.none().fields(PAGE_FIELDS), MAX_ROWS)
                .stream().map(DashboardService::page).toList();
        return new Tree(folders, pages);
    }

    /** A page and its cells in reading order. Empty when the page does not exist. */
    public Optional<PageDetail> page(AlmProjectRef project, String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,8}")) {
            throw new IllegalArgumentException("dashboard page id must be a positive number");
        }
        String[] fields = java.util.stream.Stream.concat(java.util.Arrays.stream(PAGE_FIELDS),
                java.util.stream.Stream.of("description")).toArray(String[]::new);
        List<AlmEntityPage.AlmEntity> rows = entities.page(project, "dashboard-pages",
                AlmQuery.none().filter("id", id).fields(fields)).entities();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        AlmEntityPage.AlmEntity p = rows.getFirst();
        List<AlmEntityPage.AlmEntity> items = entities.dashboardPageItems(project, id).entities();

        List<String> targets = items.stream().map(i -> v(i, "analysis-item-id"))
                .filter(t -> t != null && t.matches("[1-9][0-9]{0,8}")).distinct().toList();
        // One id[a OR b ...] read per chunk (probe 65; AlmQuery leaves chunking to the caller, Q48).
        java.util.Map<String, AlmEntityPage.AlmEntity> named = new java.util.HashMap<>();
        for (int at = 0; at < targets.size(); at += LOOKUP_CHUNK) {
            List<String> chunk = targets.subList(at, Math.min(targets.size(), at + LOOKUP_CHUNK));
            entities.page(project, "analysis-items", AlmQuery.none().filterAnyOf("id", chunk)
                            .fields("id", "name", "sub-type").pageSize(chunk.size())).entities().stream()
                    .filter(a -> v(a, "id") != null)
                    .forEach(a -> named.putIfAbsent(v(a, "id"), a));
        }

        List<Cell> cells = items.stream().map(i -> {
                    AlmEntityPage.AlmEntity target = named.get(v(i, "analysis-item-id"));
                    return new Cell(v(i, "id"), v(i, "analysis-item-id"), num(i, "position-row"),
                            num(i, "position-column"), Math.max(1, num(i, "width")), Math.max(1, num(i, "height")),
                            target == null ? null : v(target, "name"), target == null ? null : v(target, "sub-type"));
                })
                .sorted(Comparator.comparingInt(Cell::row).thenComparingInt(Cell::column))
                .toList();
        return Optional.of(new PageDetail(page(p), v(p, "description"), cells));
    }

    private static final String[] PAGE_FIELDS =
            {"id", "name", "title", "parent-id", "public", "owner", "last-modified"};

    private static Page page(AlmEntityPage.AlmEntity e) {
        return new Page(v(e, "id"), v(e, "name"), v(e, "title"), v(e, "parent-id"), yes(e, "public"), v(e, "owner"),
                v(e, "last-modified"));
    }

    private static int num(AlmEntityPage.AlmEntity e, String field) {
        try {
            return Math.max(0, Integer.parseInt(e.first(field).orElse("0").strip()));
        } catch (NumberFormatException notANumber) {
            return 0;
        }
    }

    private static String v(AlmEntityPage.AlmEntity e, String field) {
        return e.first(field).filter(s -> !s.isEmpty()).orElse(null);
    }

    private static boolean yes(AlmEntityPage.AlmEntity e, String field) {
        return "Y".equalsIgnoreCase(e.first(field).orElse(""));
    }
}
