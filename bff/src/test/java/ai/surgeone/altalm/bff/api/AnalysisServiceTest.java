package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Analysis View over REST (probe 61): the tree, one item, and the axes of a graph definition. */
class AnalysisServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    /** The shape probe 61 read from a sandbox Summary Graph - attribute names as ALM writes them. */
    static final String SUMMARY = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><AnalysisDefinition Version=\"1.1\" "
            + "GraphProviderId=\"QC.Graph.Provider\" GroupByField=\"RQ_REQ_PRIORITY\" ForceRefresh=\"False\" "
            + "SelectedProjects=\"CURRENT-PROJECT-UID\" SumOfField=\"\" XAxisField=\"RQ_REQ_STATUS\" "
            + "ShowFullPath=\"False\"><Filter FilterState=\"Context\" FilterFormat=\"Frec\"><![CDATA[]]></Filter>"
            + "</AnalysisDefinition>";

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AnalysisService service = new AnalysisService(entities);

    private static AlmEntityPage.AlmEntity row(String type, String... kv) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            fields.put(kv[i], List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity(type, fields, 0, "Success", "");
    }

    @Test
    @DisplayName("a graph definition yields its axes by physical name; an empty Filter is not a filter")
    void axes() {
        AnalysisService.GraphDefinition g = AnalysisService.graphOf(SUMMARY);
        assertThat(new AnalysisService.GraphDefinition(g.xAxisField(), g.groupByField(), g.sumOfField(), g.filtered()))
                .isEqualTo(new AnalysisService.GraphDefinition("RQ_REQ_STATUS", "RQ_REQ_PRIORITY", null, false));
        // Every root attribute is kept, for the graph kinds that need more than the axes (Age: AgeGrouping, MaxAge).
        assertThat(g.attribute("Version")).isEqualTo("1.1");
        assertThat(g.attribute("SumOfField")).isNull();
        // Unreadable filter text counts as filtered; a sort-only filter does not (probe 62).
        assertThat(AnalysisService.graphOf(SUMMARY.replace("<![CDATA[]]>", "<![CDATA[x]]>")).filtered()).isTrue();
        assertThat(AnalysisService.graphOf(SUMMARY.replace("<![CDATA[]]>",
                "<![CDATA[[Filter]{  TableName:REQ,  ColumnName:RQ_REQ_DATE,  SortOrder:1,  NO_CASE:  }]]>")).filtered())
                .isFalse();
    }

    @Test
    @DisplayName("project XML is parsed with DOCTYPEs refused - no entity can reach the file system or network")
    void noDoctype() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"file:///c:/windows/win.ini\">]>"
                + "<AnalysisDefinition XAxisField=\"&x;\"/>";
        assertThat(AnalysisService.graphOf(xxe)).isNull();
        assertThat(AnalysisService.graphOf("not xml")).isNull();
        assertThat(AnalysisService.graphOf("<Other XAxisField=\"A\"/>")).isNull();
        assertThat(AnalysisService.graphOf("")).isNull();
    }

    @Test
    @DisplayName("the tree is both collections, mapped field by field")
    void tree() {
        when(entities.pageAll(eq(P), eq("analysis-item-folders"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("analysis-item-folder", "id", "1", "name", "Public", "parent-id", "0",
                        "public", "Y", "owner", "u", "logical-name", "hp.analysis.public")));
        when(entities.pageAll(eq(P), eq("analysis-items"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("analysis-item", "id", "1001", "name", "By status", "parent-id", "1",
                        "type", "Graph", "sub-type", "SummaryGraph", "module", "defect", "public", "N")));
        AnalysisService.Tree t = service.tree(P);
        assertThat(t.folders()).containsExactly(new AnalysisService.Folder("1", "Public", "0", true, "u", "hp.analysis.public"));
        assertThat(t.items()).singleElement().satisfies(i -> {
            assertThat(i.subType()).isEqualTo("SummaryGraph");
            assertThat(i.isPublic()).isFalse();
            assertThat(i.owner()).isNull();
        });
    }

    @Test
    @DisplayName("one item: a graph gets its axes, a report does not; a missing id is empty; a bad id is refused")
    void detail() {
        when(entities.page(eq(P), eq("analysis-items"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(row("analysis-item", "id", "7", "type", "Graph",
                        "filter-data", SUMMARY, "description", "<html><body>d</body></html>")), 1))
                .thenReturn(new AlmEntityPage(List.of(row("analysis-item", "id", "8", "type", "TemplateReport",
                        "filter-data", SUMMARY)), 1))
                .thenReturn(new AlmEntityPage(List.of(), 0));
        assertThat(service.detail(P, "7")).get().satisfies(d -> {
            assertThat(d.graph().xAxisField()).isEqualTo("RQ_REQ_STATUS");
            assertThat(d.description()).contains("d");
        });
        assertThat(service.detail(P, "8")).get().satisfies(d -> assertThat(d.graph()).isNull());
        assertThat(service.detail(P, "9")).isEmpty();
        assertThatThrownBy(() -> service.detail(P, "1;2")).isInstanceOf(IllegalArgumentException.class);
    }
}
