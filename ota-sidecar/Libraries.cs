using System;
using System.Collections;
using System.Collections.Generic;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// ALM's Libraries module, read over OTA (P7d, probe 71). READ-ONLY. REST has no library, library part or baseline
    /// resource; TDConnection.LibraryFolderFactory / LibraryFactory and each library's LibraryPartFactory and
    /// BaselineFactory have them. Field names are the ones probe 71 read from this client's factories.
    ///
    /// ⚠️ Probe 71: an unfiltered LibraryPartFactory.NewList("") on library 1002 listed library 1001's part, and not its
    /// own. So a library's parts and baselines are listed through a filter on the owning id, and every row is checked
    /// against that id again before it is returned - a row owned by another library is dropped, never shown.
    /// </summary>
    static class Libraries
    {
        static readonly string[] FolderFields = { "LIBFOL_ID", "LIBFOL_NAME", "LIBFOL_PARENT_ID" };

        static readonly string[] LibraryFields =
        {
            "LIB_ID", "LIB_NAME", "LIB_PARENT_ID", "LIB_TYPE", "LIB_DESCRIPTION", "LIB_CREATED_BY", "LIB_CREATION_DATE",
        };

        static readonly string[] PartFields =
        {
            "LIBPRT_ID", "LIBPRT_NAME", "LIBPRT_LIB_ID", "LIBPRT_ROOT_ENTITY", "LIBPRT_ROOT_KEY",
        };

        static readonly string[] BaselineFields =
        {
            "BL_ID", "BL_NAME", "BL_LIB_ID", "BL_CAPTURE_STATE", "BL_IS_REPOSITORY_CAPTURED", "BL_DESCRIPTION",
            "BL_CREATED_BY", "BL_CREATION_DATE",
        };

        /// <summary>{folders: [...], libraries: [{LIB_ID, ..., parts: [...], baselines: [...]}]}.</summary>
        public static Dictionary<string, object> List(object td)
        {
            var folders = new List<object>();
            foreach (object f in (IEnumerable)Com.Call(Com.Get(td, "LibraryFolderFactory"), "NewList", ""))
            {
                folders.Add(Fields(f, FolderFields));
            }
            var libraries = new List<object>();
            foreach (object lib in (IEnumerable)Com.Call(Com.Get(td, "LibraryFactory"), "NewList", ""))
            {
                Dictionary<string, object> row = Fields(lib, LibraryFields);
                string id = Convert.ToString(Com.Get(lib, "ID"));
                row["LIB_ID"] = id;
                row["parts"] = Owned(Com.Get(lib, "LibraryPartFactory"), "LIBPRT_LIB_ID", id, PartFields);
                row["baselines"] = Owned(Com.Get(lib, "BaselineFactory"), "BL_LIB_ID", id, BaselineFields);
                libraries.Add(row);
            }
            return new Dictionary<string, object> { { "folders", folders }, { "libraries", libraries } };
        }

        /// <summary>The factory's rows whose owner field is this id, through a filter, re-checked row by row.</summary>
        static List<object> Owned(object factory, string ownerField, string id, string[] names)
        {
            object filter = Com.Get(factory, "Filter");
            Com.Set(filter, "Filter", ownerField, id);
            var rows = new List<object>();
            foreach (object item in (IEnumerable)Com.Call(filter, "NewList"))
            {
                Dictionary<string, object> row = Fields(item, names);
                object owner;
                if (row.TryGetValue(ownerField, out owner) && Convert.ToString(owner) == id)
                {
                    rows.Add(row);
                }
            }
            return rows;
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
                    // Dates in ALM's own wire shape (ALM time, no zone), not the host culture's.
                    row[name] = v == null || v is DBNull ? null
                        : v is DateTime ? ((DateTime)v).ToString("yyyy-MM-dd HH:mm:ss", System.Globalization.CultureInfo.InvariantCulture)
                        : Convert.ToString(v, System.Globalization.CultureInfo.InvariantCulture);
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
