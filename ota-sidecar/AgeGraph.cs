using System;
using System.Collections.Generic;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// ALM's defect Age graph, built by ALM itself over OTA (probe 66). READ-ONLY: building a graph writes nothing.
    ///
    /// BugFactory.BuildAgeGraph(GroupByField, SumOfField, MaxAge, MaxCols, Filter, ForceRefresh, ShowFullPath), as the
    /// client's type library spells it. ⚠️ Filter must be a real TDFilter (BugFactory.Filter): leaving it out, or passing
    /// Missing, is E_INVALIDARG. Each ROW is an age period ALM names ("1D", "2W", "4M" - only periods holding a defect),
    /// each COLUMN a value of the group-by field ("&lt;Total&gt;" when there is none, "&lt;unknown&gt;" for an empty
    /// value). Conditions go on the filter by PHYSICAL column name, in ALM's own filter grammar.
    /// </summary>
    static class AgeGraph
    {
        public static Dictionary<string, object> Build(object td, string groupBy, IList<KeyValuePair<string, string>> where)
        {
            object factory = Com.Get(td, "BugFactory");
            object filter = Com.Get(factory, "Filter");
            foreach (var condition in where)
            {
                Com.Set(filter, "Filter", condition.Key, condition.Value);
            }
            object graph = Com.Call(factory, "BuildAgeGraph", groupBy ?? "", "", 0, 0, filter, false, false);

            int cols = Convert.ToInt32(Com.Get(graph, "ColCount"));
            int rows = Convert.ToInt32(Com.Get(graph, "RowCount"));
            if (cols == 0 || rows == 0)
            {
                // GraphTotal throws "Empty graph data." on an empty graph (probe 66).
                return new Dictionary<string, object>
                {
                    { "columns", new List<string>() }, { "rows", new List<object>() }, { "total", 0L },
                };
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
            return new Dictionary<string, object>
            {
                { "columns", columns },
                { "rows", outRows },
                { "total", Convert.ToInt64(Com.Get(graph, "GraphTotal")) },
            };
        }
    }
}
