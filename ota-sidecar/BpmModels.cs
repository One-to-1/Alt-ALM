using System;
using System.Collections;
using System.Collections.Generic;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// ALM's Business Models, read over OTA (probe 67). READ-ONLY. REST has the folders (bpm-folders) and the links, but
    /// no model, element or path resource at all; TDConnection.BPModelFactory and each model's own
    /// BPModelElementFactory / BPModelPathFactory have them. Elements carry the imported diagram's geometry
    /// (BPME_LOCATION_X/Y, BPME_WIDTH/HEIGHT; connectors BPME_POINTS "x,y_x,y_..." and BPME_SOURCE_GUID/TARGET_GUID),
    /// which is what lets Alt-ALM draw a model rather than only list it.
    /// </summary>
    static class BpmModels
    {
        static readonly string[] ModelFields =
        {
            "BPMM_ID", "BPMM_NAME", "BPMM_PARENT_ID", "BPMM_NOTATION", "BPMM_NOTATION_VERSION", "BPMM_AUTHOR",
            "BPMM_STATUS", "BPMM_PRIORITY", "BPMM_ACTIVITIES_COUNT", "BPMM_PATHS_COUNT", "BPMM_IS_SUB_MODEL",
            "BPMM_SOURCE_FILE_NAME", "BPMM_IMPORT_DATE", "BPMM_VENDOR",
        };

        static readonly string[] ElementFields =
        {
            "BPME_ID", "BPME_GUID", "BPME_NAME", "BPME_ELEMENT_TYPE_ID", "BPME_SUBTYPE_ID", "BPME_LOCATION_X",
            "BPME_LOCATION_Y", "BPME_WIDTH", "BPME_HEIGHT", "BPME_POINTS", "BPME_SOURCE_GUID", "BPME_TARGET_GUID",
            "BPME_POOL_GUID", "BPME_LANE_GUID", "BPME_EMBEDDED_IN_GUID", "BPME_IS_VISIBLE", "BPME_IS_TESTABLE",
            "BPME_STATUS", "BPME_REP_REQ_ID",
        };

        static readonly string[] PathFields =
        {
            "BPMP_ID", "BPMP_NAME", "BPMP_ACTIVITIES_COUNT", "BPMP_STATUS", "BPMP_PRIORITY", "BPMP_REP_REQ_ID",
        };

        /// <summary>Every model, without its elements: {models: [{BPMM_ID: "1", ...}]}.</summary>
        public static Dictionary<string, object> List(object td)
        {
            var models = new List<object>();
            foreach (object m in (IEnumerable)Com.Call(Com.Get(td, "BPModelFactory"), "NewList", ""))
            {
                models.Add(Fields(m, ModelFields));
            }
            return new Dictionary<string, object> { { "models", models } };
        }

        /// <summary>One model with its elements and paths: {model: {...}, elements: [...], paths: [...]}.</summary>
        public static Dictionary<string, object> Read(object td, int id)
        {
            object model = Com.Get(Com.Get(td, "BPModelFactory"), "Item", id);
            var elements = new List<object>();
            foreach (object e in (IEnumerable)Com.Call(Com.Get(model, "BPModelElementFactory"), "NewList", ""))
            {
                elements.Add(Fields(e, ElementFields));
            }
            var paths = new List<object>();
            foreach (object p in (IEnumerable)Com.Call(Com.Get(model, "BPModelPathFactory"), "NewList", ""))
            {
                paths.Add(Fields(p, PathFields));
            }
            return new Dictionary<string, object>
            {
                { "model", Fields(model, ModelFields) }, { "elements", elements }, { "paths", paths },
            };
        }

        /// <summary>The named fields as strings; a field this project's schema lacks is left out, not an error.</summary>
        static Dictionary<string, object> Fields(object item, string[] names)
        {
            var row = new Dictionary<string, object>();
            foreach (string name in names)
            {
                try
                {
                    object v = Com.Get(item, "Field", name);
                    row[name] = v == null || v is DBNull ? null : Convert.ToString(v);
                }
                catch (Exception)
                {
                    // An unknown field throws; the rest of the row is still worth having.
                }
            }
            return row;
        }
    }
}
