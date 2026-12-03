package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * ALM's Analysis View, read over REST (probe 61). READ-ONLY.
 *
 * <p>⚠️ The module rail used to call this sidecar-only: probe 12 had found the business views and report templates
 * over OTA and nobody had tried REST. Probe 61 did: {@code analysis-item-folders} and {@code analysis-items} answer
 * 200 with the whole tree (sandbox: 22 folders, 79 items - 56 template reports, 23 graphs). A graph's definition is
 * a small XML document in {@code filter-data}; this reads only its axis attributes, and says whether it carries a
 * filter, rather than pretending to interpret ALM's filter format.
 */
@Service
public class AnalysisService {

    /** More than this is not a tree anyone browses, and refusing beats half-reading it. */
    static final int MAX_ROWS = 2000;

    /**
     * {@code logicalName} tells ALM's own folders apart: {@code hp.analysis.public} / {@code hp.analysis.private} are
     * the tree a user browses; the other roots ({@code hp.qc.defect-main-analysis-menu}, ...) back each module's
     * Analysis menu and the built-in reports, and the stock Analysis View does not show them as peers (probe 61).
     */
    public record Folder(String id, String name, String parentId, boolean isPublic, String owner, String logicalName) {
    }

    public record Item(String id, String name, String parentId, String type, String subType, String module,
                       boolean isPublic, String owner, String lastModified) {
    }

    public record Tree(List<Folder> folders, List<Item> items) {
    }

    /**
     * A graph's axes, by ALM's PHYSICAL column names ({@code RQ_REQ_STATUS}) as the definition stores them.
     * {@code filtered} is true when the definition carries a filter, which Alt-ALM does not interpret.
     */
    public record GraphDefinition(String xAxisField, String groupByField, String sumOfField, boolean filtered,
                                  String filter, Map<String, String> attributes) {
        public GraphDefinition {
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }

        /** Without the other attributes - the shape Summary graphs need. */
        public GraphDefinition(String xAxisField, String groupByField, String sumOfField, boolean filtered,
                               String filter) {
            this(xAxisField, groupByField, sumOfField, filtered, filter, Map.of());
        }

        /** Without the raw filter - the shape tests and older callers build. */
        public GraphDefinition(String xAxisField, String groupByField, String sumOfField, boolean filtered) {
            this(xAxisField, groupByField, sumOfField, filtered, null);
        }

        /** A root attribute of the definition ({@code AgeGrouping}, {@code MaxAge}, ...), or null. */
        public String attribute(String name) {
            String value = attributes.get(name);
            return value == null || value.isBlank() ? null : value;
        }
    }

    public record Detail(Item item, String description, GraphDefinition graph) {
    }

    private final AlmEntityClient entities;

    public AnalysisService(AlmEntityClient entities) {
        this.entities = entities;
    }

    public Tree tree(AlmProjectRef project) {
        List<Folder> folders = entities.pageAll(project, "analysis-item-folders",
                        AlmQuery.none().fields("id", "name", "parent-id", "public", "owner", "logical-name"),
                        MAX_ROWS)
                .stream()
                .map(f -> new Folder(v(f, "id"), v(f, "name"), v(f, "parent-id"), yes(f, "public"), v(f, "owner"),
                        v(f, "logical-name")))
                .toList();
        List<Item> items = entities.pageAll(project, "analysis-items", AlmQuery.none().fields(ITEM_FIELDS), MAX_ROWS)
                .stream().map(AnalysisService::item).toList();
        return new Tree(folders, items);
    }

    /** One item, with its description and - for a graph - its axes. Empty when the id does not exist. */
    public Optional<Detail> detail(AlmProjectRef project, String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,8}")) {
            throw new IllegalArgumentException("analysis item id must be a positive number");
        }
        String[] fields = java.util.stream.Stream.concat(java.util.Arrays.stream(ITEM_FIELDS),
                java.util.stream.Stream.of("description", "filter-data")).toArray(String[]::new);
        List<AlmEntityPage.AlmEntity> rows = entities.page(project, "analysis-items",
                AlmQuery.none().filter("id", id).fields(fields)).entities();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        AlmEntityPage.AlmEntity e = rows.getFirst();
        GraphDefinition graph = "Graph".equals(v(e, "type")) ? graphOf(v(e, "filter-data")) : null;
        return Optional.of(new Detail(item(e), v(e, "description"), graph));
    }

    private static final String[] ITEM_FIELDS =
            {"id", "name", "parent-id", "type", "sub-type", "module", "public", "owner", "last-modified"};

    private static Item item(AlmEntityPage.AlmEntity e) {
        return new Item(v(e, "id"), v(e, "name"), v(e, "parent-id"), v(e, "type"), v(e, "sub-type"),
                v(e, "module"), yes(e, "public"), v(e, "owner"), v(e, "last-modified"));
    }

    /**
     * The axes of a graph definition, or null when it cannot be read. Parsed with DOCTYPEs and external entities
     * refused: the XML is project data, and a parser that resolved entities would let it reach the network.
     */
    static GraphDefinition graphOf(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            Element root = f.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
            if (!"AnalysisDefinition".equals(root.getTagName())) {
                return null;
            }
            StringBuilder raw = new StringBuilder();
            var filters = root.getElementsByTagName("Filter");
            for (int i = 0; i < filters.getLength(); i++) {
                raw.append(filters.item(i).getTextContent());
            }
            String filter = raw.toString().isBlank() ? null : raw.toString().strip();
            // "Filtered" means a condition, not merely a Filter element: a sort-only block filters nothing (probe 62).
            boolean filtered;
            try {
                filtered = !FrecFilter.conditions(filter).isEmpty();
            } catch (IllegalArgumentException unreadable) {
                filtered = true;
            }
            Map<String, String> attributes = new java.util.LinkedHashMap<>();
            var all = root.getAttributes();
            for (int i = 0; i < all.getLength(); i++) {
                attributes.put(all.item(i).getNodeName(), all.item(i).getNodeValue());
            }
            // Progress/Trend keep their period on a child: <DateRange PeriodType="Last" LastCount="7" .../> (probe 65).
            var ranges = root.getElementsByTagName("DateRange");
            if (ranges.getLength() > 0) {
                var range = ranges.item(0).getAttributes();
                for (int i = 0; i < range.getLength(); i++) {
                    attributes.put("DateRange." + range.item(i).getNodeName(), range.item(i).getNodeValue());
                }
            }
            return new GraphDefinition(attr(root, "XAxisField"), attr(root, "GroupByField"),
                    attr(root, "SumOfField"), filtered, filter, attributes);
        } catch (Exception e) {
            return null;
        }
    }

    private static String attr(Element e, String name) {
        String value = e.getAttribute(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static String v(AlmEntityPage.AlmEntity e, String field) {
        return e.first(field).filter(s -> !s.isEmpty()).orElse(null);
    }

    private static boolean yes(AlmEntityPage.AlmEntity e, String field) {
        return "Y".equalsIgnoreCase(e.first(field).orElse(""));
    }
}
