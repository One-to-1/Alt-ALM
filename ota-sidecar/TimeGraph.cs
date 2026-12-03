using System;
using System.Collections.Generic;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// ALM's Progress and Trend graphs, built by ALM itself through TDConnection.GraphBuilder (probe 66). READ-ONLY.
    ///
    /// CreateGraphDefinition(module, type) with tagTDAPI_MODULE (DEFECT 0, TEST_PLANNING 1, TEST_EXECUTION 2,
    /// REQUIREMENT 3) and tagTDAPI_GRAPH_TYPE (PROGRESS 2, TREND 3); Property(GRAPH_GROUP_BY = 1) and
    /// Property(GRAPH_START_DATE = 3). The definition's Filter starts out null: conditions go on the module factory's
    /// own TDFilter, which is then assigned. Each ROW is a day offset from the graph's StartDate ("0", "*1", "2" ... -
    /// what the "*" marks is not documented and is not used); a Trend graph starts at its first recorded change, not at
    /// the date asked for. A graph with nothing in it reports 0 x 0 and throws "Empty graph data." from GraphTotal -
    /// returned as no rows.
    /// </summary>
    static class TimeGraph
    {
        static readonly Dictionary<string, KeyValuePair<int, string>> Modules =
            new Dictionary<string, KeyValuePair<int, string>>
            {
                { "defect", new KeyValuePair<int, string>(0, "BugFactory") },
                { "test", new KeyValuePair<int, string>(1, "TestFactory") },
                { "test-instance", new KeyValuePair<int, string>(2, "TSTestFactory") },
                { "requirement", new KeyValuePair<int, string>(3, "ReqFactory") },
            };

        public static bool IsModule(string module)
        {
            return module != null && Modules.ContainsKey(module);
        }

        public static Dictionary<string, object> Build(object td, string type, string module, string groupBy,
            DateTime since, IList<KeyValuePair<string, string>> where)
        {
            var m = Modules[module];
            object builder = Com.Get(td, "GraphBuilder");
            object def = Com.Call(builder, "CreateGraphDefinition", m.Key, type == "trend" ? 3 : 2);
            if (!string.IsNullOrEmpty(groupBy))
            {
                Com.Set(def, "Property", 1, groupBy);
            }
            Com.Set(def, "Property", 3, since);
            if (where.Count > 0)
            {
                object filter = Com.Get(Com.Get(td, m.Value), "Filter");
                foreach (var condition in where)
                {
                    Com.Set(filter, "Filter", condition.Key, condition.Value);
                }
                Com.Set(def, "Filter", filter);
            }

            var empty = new Dictionary<string, object>
            {
                { "startDate", null }, { "columns", new List<string>() }, { "rows", new List<object>() },
                { "total", 0L },
            };
            object graph;
            try
            {
                graph = Com.Call(builder, "BuildGraph", def);
            }
            catch (Exception e)
            {
                if ((Com.Unwrap(e).Message ?? "").Contains("Empty graph data"))
                {
                    return empty;
                }
                throw;
            }

            // An empty graph builds fine and reports 0 x 0; it is GraphTotal that then throws "Empty graph data."
            int cols = Convert.ToInt32(Com.Get(graph, "ColCount"));
            int rows = Convert.ToInt32(Com.Get(graph, "RowCount"));
            if (cols == 0 || rows == 0)
            {
                return empty;
            }
            var columns = new List<string>();
            for (int c = 0; c < cols; c++)
            {
                columns.Add(Convert.ToString(Com.Get(graph, "ColName", c)));
            }
            var outRows = new List<object>();
            for (int r = 0; r < rows; r++)
            {
                var cells = new List<long>();
                for (int c = 0; c < cols; c++)
                {
                    cells.Add(Convert.ToInt64(Com.Get(graph, "Data", c, r)));
                }
                outRows.Add(new Dictionary<string, object>
                {
                    { "name", Convert.ToString(Com.Get(graph, "RowName", r)) },
                    { "cells", cells },
                });
            }
            DateTime start = Convert.ToDateTime(Com.Get(graph, "StartDate"));
            return new Dictionary<string, object>
            {
                { "startDate", start.ToString("yyyy-MM-dd") },
                { "columns", columns },
                { "rows", outRows },
                { "total", Convert.ToInt64(Com.Get(graph, "GraphTotal")) },
            };
        }
    }
}
