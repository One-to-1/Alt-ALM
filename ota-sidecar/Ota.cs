using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;

namespace AltAlm.OtaSidecar
{
    /// <summary>The URL and API key, in the same JSON shape as Secrets/ALM_API_credentials.json.</summary>
    sealed class Credentials
    {
        public string Url;
        public string Key;
        public string Secret;

        public static Credentials Load(string file)
        {
            var map = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(File.ReadAllText(file));
            string url = ((string)map["alm_adress"]).TrimEnd('/');
            if (!url.EndsWith("/qcbin", StringComparison.OrdinalIgnoreCase))
            {
                url += "/qcbin";
            }
            return new Credentials { Url = url, Key = (string)map["api_key"], Secret = (string)map["api_secret"] };
        }

        /// <summary>Never renders a value - the same rule as the BFF's AlmCredentials.</summary>
        public override string ToString()
        {
            return "Credentials[REDACTED]";
        }
    }

    /// <summary>
    /// The credentials file, re-read on every request (P7c): the BFF rewrites it - atomically - when the API key is
    /// rotated from the portal, and the sidecar must follow without a restart. A read that fails keeps the last good
    /// copy rather than failing the request.
    /// </summary>
    sealed class CredentialSource
    {
        readonly string file;
        Credentials last;

        public CredentialSource(string file, Credentials first)
        {
            this.file = file;
            this.last = first;
        }

        public Credentials Current()
        {
            try
            {
                last = Credentials.Load(file);
            }
            catch (Exception)
            {
                // Keep the last good key; the file is replaced by an atomic move, so this is a transient read error.
            }
            return last;
        }
    }

    sealed class Masker
    {
        readonly List<string> terms = new List<string>();

        public Masker(Credentials c, string domain, string project)
        {
            string host = null;
            try
            {
                host = new Uri(c.Url).Host;
            }
            catch (UriFormatException)
            {
            }
            foreach (var t in new[] { c.Url, c.Key, c.Secret, domain, project, host })
            {
                if (!string.IsNullOrEmpty(t) && t.Length > 2)
                {
                    terms.Add(t);
                }
            }
        }

        public string Mask(string s)
        {
            if (s == null)
            {
                return "";
            }
            foreach (var t in terms)
            {
                s = Regex.Replace(s, Regex.Escape(t), "REDACTED", RegexOptions.IgnoreCase);
            }
            return s;
        }
    }

    /// <summary>
    /// Runs one OTA job on its own STA thread (OTA is an apartment-threaded COM server; HttpListener hands
    /// requests over on MTA pool threads) with a connection opened by API key and always released.
    /// </summary>
    sealed class OtaRunner
    {
        readonly CredentialSource source;
        readonly object gate = new object();

        public OtaRunner(CredentialSource source)
        {
            this.source = source;
        }

        public T Run<T>(string domain, string project, Func<object, T> job)
        {
            lock (gate)
            {
                T result = default(T);
                Exception failure = null;
                var thread = new Thread(() =>
                {
                    object td = null;
                    try
                    {
                        Type t = Type.GetTypeFromProgID(Health.ProgId, true);
                        td = Activator.CreateInstance(t);
                        // Return values are project lists - discarded, never printed.
                        Credentials creds = source.Current();
                        Com.Call(td, "InitConnectionWithApiKeyEx", creds.Url, creds.Key, creds.Secret);
                        Com.Call(td, "Connect", domain, project);
                        result = job(td);
                    }
                    catch (Exception e)
                    {
                        failure = Com.Unwrap(e);
                    }
                    finally
                    {
                        if (td != null)
                        {
                            try { Com.Call(td, "Disconnect"); } catch (Exception) { }
                            try { Com.Call(td, "ReleaseConnection"); } catch (Exception) { }
                        }
                    }
                });
                thread.SetApartmentState(ApartmentState.STA);
                thread.IsBackground = true;
                thread.Start();
                thread.Join();
                if (failure != null)
                {
                    throw new InvalidOperationException(failure.Message, failure);
                }
                return result;
            }
        }
    }

    /// <summary>Late-bound IDispatch calls, so the build needs no interop assembly for a client it may not have.</summary>
    static class Com
    {
        /// <summary>Late binding wraps every COM error in TargetInvocationException; the message that matters is inside.</summary>
        public static Exception Unwrap(Exception e)
        {
            while (e is TargetInvocationException && e.InnerException != null)
            {
                e = e.InnerException;
            }
            return e;
        }

        public static object Call(object target, string method, params object[] args)
        {
            return target.GetType().InvokeMember(method, BindingFlags.InvokeMethod, null, target, args);
        }

        public static object Get(object target, string property, params object[] args)
        {
            return target.GetType().InvokeMember(property, BindingFlags.GetProperty, null, target, args);
        }

        /// <summary>A parameterized property set - the indices first, the value last (TDFilter.Filter(field) = v).</summary>
        public static void Set(object target, string property, params object[] indicesThenValue)
        {
            target.GetType().InvokeMember(property, BindingFlags.SetProperty, null, target, indicesThenValue);
        }
    }

    /// <summary>
    /// The four RBQM tables only OTA can read (probe 12), in the exact format scripts/probe/rbt-policy-export.ps1
    /// wrote and the BFF's RbtPolicy reads: {@code alt-alm.rbt-policy/1}. Indices are 1-based and positional -
    /// element [a-1][b-1] is Property(a, b).
    /// </summary>
    static class RbtPolicyReader
    {
        public static Dictionary<string, object> Read(object td)
        {
            object cust = Com.Get(td, "Customization");
            try { Com.Call(cust, "Load"); } catch (Exception) { }
            object rbt = Com.Get(cust, "RBT");
            var levels = new List<int>();
            for (int i = 1; i <= 4; i++)
            {
                levels.Add(Convert.ToInt32(Com.Get(rbt, "TestingLevelPercentage", i)));
            }
            var effort = new List<double>();
            for (int i = 1; i <= 3; i++)
            {
                effort.Add(Convert.ToDouble(Com.Get(rbt, "TestingEffortForFCLevel", i)));
            }
            return new Dictionary<string, object>
            {
                { "format", "alt-alm.rbt-policy/1" },
                { "capturedAt", DateTime.UtcNow.ToString("o") },
                { "source", "OTA Customization.RBT (sidecar)" },
                { "riskCalculationMatrix", Grid(rbt, "RiskCalculationMatrix") },
                { "testingPolicyMatrix", Grid(rbt, "TestingPolicyMatrix") },
                { "testingLevelPercentage", levels },
                { "testingEffortForFcLevel", effort },
                { "displayedTimeUnits", Convert.ToString(Com.Get(rbt, "DisplayedTimeUnits")) },
            };
        }

        static List<List<int>> Grid(object rbt, string name)
        {
            var rows = new List<List<int>>();
            for (int a = 1; a <= 3; a++)
            {
                var row = new List<int>();
                for (int b = 1; b <= 3; b++)
                {
                    row.Add(Convert.ToInt32(Com.Get(rbt, name, a, b)));
                }
                rows.Add(row);
            }
            return rows;
        }

        /// <summary>Same rule as RbtPolicyStore.fileName in the BFF.</summary>
        public static string FileName(string domain, string project)
        {
            return Regex.Replace(domain + "__" + project, "[^A-Za-z0-9_.-]", "_") + ".json";
        }
    }
}
