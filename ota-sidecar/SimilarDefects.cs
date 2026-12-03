using System;
using System.Collections;
using System.Collections.Generic;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// Feasibility #108, probe 59: ALM's "Find Similar Defects" - OTA only, no REST resource. READ-ONLY.
    ///
    /// Two calls, as the client's type library spells them:
    ///   Bug.FindSimilarBugs(SimilarityRatio)                - "similarities to this defect"; leaves the defect out
    ///   BugFactory.FindSimilarBugs(Pattern, SimilarityRatio) - free text over summaries and descriptions
    /// Both return defects and no score. Higher ratio = stricter: on the sandbox each stricter result was the head of the
    /// looser one (10 -> 50 -> 90 gave 13 -> 2 -> 1), consistent with ALM ordering by similarity - so the order is kept.
    /// </summary>
    static class SimilarDefects
    {
        public static Dictionary<string, object> Find(object td, string id, string text, int ratio)
        {
            object factory = Com.Get(td, "BugFactory");
            object result = id != null
                ? Com.Call(Com.Get(factory, "Item", int.Parse(id)), "FindSimilarBugs", ratio)
                : Com.Call(factory, "FindSimilarBugs", text, ratio);
            var ids = new List<string>();
            foreach (object bug in (IEnumerable)result)
            {
                string bugId = Convert.ToString(Com.Get(bug, "ID"));
                if (bugId != id && !ids.Contains(bugId))
                {
                    ids.Add(bugId);
                }
            }
            return new Dictionary<string, object> { { "ratio", ratio }, { "ids", ids } };
        }
    }
}
