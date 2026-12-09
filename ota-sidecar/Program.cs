using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Text;
using System.Web.Script.Serialization;

namespace AltAlm.OtaSidecar
{
    /// <summary>
    /// The OTA sidecar (ADR 0003): the one process in Alt-ALM that loads COM. It listens on LOOPBACK only,
    /// for the BFF on the same machine; the browser never reaches it.
    ///
    /// Routes:
    ///   GET  /health                               - process bitness and whether the OTA client is registered
    ///   POST /rbt-policy?domain=D&amp;project=P   - read the project's RBQM policy over OTA (read-only in ALM),
    ///                                                write DOMAIN__PROJECT.json into --policy-dir, return it
    ///   GET  /similar-defects?domain&amp;project&amp;ratio=R&amp;(id=N | text=T)
    ///                                              - ALM's Find Similar Defects (read-only): {ratio, ids} in ALM's order
    ///   GET  /age-graph?domain&amp;project&amp;[groupBy=COL]&amp;[field=COL&amp;cond=C]...
    ///                                              - ALM's defect Age graph (read-only): {columns, rows, total}
    ///   GET  /time-graph?domain&amp;project&amp;type=progress|trend&amp;module=M&amp;since=yyyy-MM-dd&amp;[groupBy]...
    ///                                              - ALM's Progress/Trend graph (read-only): {startDate, columns, rows, total}
    ///   GET  /bpm-models?domain&amp;project           - every Business Model (read-only): {models}
    ///   GET  /bpm-model?domain&amp;project&amp;id=N   - one model with its elements and paths (read-only)
    ///   GET  /libraries?domain&amp;project            - library folders, libraries, their parts and baselines (read-only)
    ///
    /// Refuses: a Host other than localhost/127.0.0.1 (DNS rebinding), any request carrying Origin (a browser),
    /// and running as a 64-bit process (the OTA client is 32-bit and would fail later, less clearly).
    /// </summary>
    public static class Program
    {
        public static int Main(string[] args)
        {
            var opts = Options.Parse(args);
            if (opts == null)
            {
                Console.Error.WriteLine("usage: altalm-ota-sidecar --credentials <file> --policy-dir <dir> [--port 8091]");
                return 2;
            }
            if (IntPtr.Size != 4)
            {
                Console.Error.WriteLine("refusing to start: the OTA client is 32-bit and this process is not");
                return 1;
            }
            Credentials creds;
            try
            {
                creds = Credentials.Load(opts.CredentialsFile);
            }
            catch (Exception e)
            {
                // Name the file's problem, never a value from it.
                Console.Error.WriteLine("cannot read credentials: " + e.GetType().Name);
                return 1;
            }
            var source = new CredentialSource(opts.CredentialsFile, creds);
            var ota = new OtaRunner(source);
            var listener = new HttpListener();
            listener.Prefixes.Add("http://localhost:" + opts.Port + "/");
            listener.Prefixes.Add("http://127.0.0.1:" + opts.Port + "/");
            listener.Start();
            Console.WriteLine("ota sidecar listening on loopback port " + opts.Port + " (32-bit)");
            while (listener.IsListening)
            {
                HttpListenerContext ctx;
                try
                {
                    ctx = listener.GetContext();
                }
                catch (HttpListenerException)
                {
                    break;
                }
                // One request at a time: OTA work is serialised anyway, and the BFF is the only caller.
                Handle(ctx, ota, opts, source);
            }
            return 0;
        }

        static void Handle(HttpListenerContext ctx, OtaRunner ota, Options opts, CredentialSource source)
        {
            var req = ctx.Request;
            try
            {
                string host = (req.Url.Host ?? "").ToLowerInvariant();
                if (host != "localhost" && host != "127.0.0.1")
                {
                    Send(ctx, 403, new Dictionary<string, object> { { "error", "unknown-host" } });
                    return;
                }
                if (!string.IsNullOrEmpty(req.Headers["Origin"]))
                {
                    Send(ctx, 403, new Dictionary<string, object> { { "error", "cross-origin" } });
                    return;
                }
                string path = req.Url.AbsolutePath.TrimEnd('/');
                if (req.HttpMethod == "GET" && path == "/health")
                {
                    Send(ctx, 200, Health.Read());
                    return;
                }
                if (req.HttpMethod == "POST" && path == "/rbt-policy")
                {
                    string domain = req.QueryString["domain"];
                    string project = req.QueryString["project"];
                    if (string.IsNullOrEmpty(domain) || string.IsNullOrEmpty(project))
                    {
                        Send(ctx, 400, new Dictionary<string, object> { { "error", "domain-and-project-required" } });
                        return;
                    }
                    var policy = ota.Run(domain, project, RbtPolicyReader.Read);
                    string json = Json.Write(policy);
                    Directory.CreateDirectory(opts.PolicyDir);
                    File.WriteAllText(Path.Combine(opts.PolicyDir, RbtPolicyReader.FileName(domain, project)), json,
                        new UTF8Encoding(false));
                    SendRaw(ctx, 200, json);
                    return;
                }
                if (req.HttpMethod == "GET" && path == "/similar-defects")
                {
                    string domain = req.QueryString["domain"];
                    string project = req.QueryString["project"];
                    string id = req.QueryString["id"];
                    string text = req.QueryString["text"];
                    int ratio;
                    bool oneSubject = (id != null) != (text != null);
                    if (string.IsNullOrEmpty(domain) || string.IsNullOrEmpty(project) || !oneSubject
                        || (id != null && !IsId(id)) || (text != null && text.Trim().Length == 0)
                        || !int.TryParse(req.QueryString["ratio"], out ratio) || ratio < 1 || ratio > 100)
                    {
                        Send(ctx, 400, new Dictionary<string, object> { { "error", "bad-request" } });
                        return;
                    }
                    Send(ctx, 200, ota.Run(domain, project, td => SimilarDefects.Find(td, id, text, ratio)));
                    return;
                }
                if (req.HttpMethod == "GET" && (path == "/age-graph" || path == "/time-graph"))
                {
                    string domain = req.QueryString["domain"];
                    string project = req.QueryString["project"];
                    string groupBy = req.QueryString["groupBy"] ?? "";
                    var where = Conditions(req);
                    bool ok = !string.IsNullOrEmpty(domain) && !string.IsNullOrEmpty(project) && where != null
                        && (groupBy.Length == 0 || IsColumn(groupBy));
                    if (ok && path == "/age-graph")
                    {
                        Send(ctx, 200, ota.Run(domain, project, td => AgeGraph.Build(td, groupBy, where)));
                        return;
                    }
                    string type = req.QueryString["type"];
                    string module = req.QueryString["module"];
                    DateTime since = DateTime.MinValue;
                    ok = ok && (type == "progress" || type == "trend") && TimeGraph.IsModule(module)
                        && DateTime.TryParseExact(req.QueryString["since"] ?? "", "yyyy-MM-dd",
                            System.Globalization.CultureInfo.InvariantCulture,
                            System.Globalization.DateTimeStyles.None, out since);
                    if (!ok)
                    {
                        Send(ctx, 400, new Dictionary<string, object> { { "error", "bad-request" } });
                        return;
                    }
                    Send(ctx, 200, ota.Run(domain, project,
                        td => TimeGraph.Build(td, type, module, groupBy, since, where)));
                    return;
                }
                if (req.HttpMethod == "GET" && (path == "/bpm-models" || path == "/bpm-model"))
                {
                    string domain = req.QueryString["domain"];
                    string project = req.QueryString["project"];
                    string id = req.QueryString["id"];
                    bool ok = !string.IsNullOrEmpty(domain) && !string.IsNullOrEmpty(project)
                        && (path == "/bpm-models" || (id != null && IsId(id)));
                    if (!ok)
                    {
                        Send(ctx, 400, new Dictionary<string, object> { { "error", "bad-request" } });
                        return;
                    }
                    Send(ctx, 200, path == "/bpm-models"
                        ? ota.Run(domain, project, BpmModels.List)
                        : ota.Run(domain, project, td => BpmModels.Read(td, int.Parse(id))));
                    return;
                }
                if (req.HttpMethod == "GET" && path == "/libraries")
                {
                    string domain = req.QueryString["domain"];
                    string project = req.QueryString["project"];
                    if (string.IsNullOrEmpty(domain) || string.IsNullOrEmpty(project))
                    {
                        Send(ctx, 400, new Dictionary<string, object> { { "error", "bad-request" } });
                        return;
                    }
                    Send(ctx, 200, ota.Run(domain, project, Libraries.List));
                    return;
                }
                Send(ctx, 404, new Dictionary<string, object> { { "error", "no-route" } });
            }
            catch (Exception e)
            {
                // A COM error can carry the ALM host (the version-mismatch message names a server DLL path).
                var masker = new Masker(source.Current(), req.QueryString["domain"], req.QueryString["project"]);
                string msg = masker.Mask(Com.Unwrap(e).Message);
                Console.Error.WriteLine("request failed: " + msg);
                Send(ctx, 502, new Dictionary<string, object> { { "error", "ota-failed" }, { "detail", msg } });
            }
        }

        /// <summary>Paired field=COL&amp;cond=C parameters, or null when any is malformed.</summary>
        static List<KeyValuePair<string, string>> Conditions(HttpListenerRequest req)
        {
            string[] fields = req.QueryString.GetValues("field") ?? new string[0];
            string[] conds = req.QueryString.GetValues("cond") ?? new string[0];
            if (fields.Length != conds.Length || fields.Length > 20)
            {
                return null;
            }
            var where = new List<KeyValuePair<string, string>>();
            for (int i = 0; i < fields.Length; i++)
            {
                if (!IsColumn(fields[i]) || conds[i].Trim().Length == 0 || conds[i].Length > 500)
                {
                    return null;
                }
                where.Add(new KeyValuePair<string, string>(fields[i], conds[i]));
            }
            return where;
        }

        /// <summary>A physical column name (BG_STATUS, BG_USER_05) - nothing else reaches a COM filter.</summary>
        static bool IsColumn(string s)
        {
            return System.Text.RegularExpressions.Regex.IsMatch(s, "^[A-Z][A-Z0-9_]{1,39}$");
        }

        static bool IsId(string s)
        {
            int n;
            return s.Length <= 9 && int.TryParse(s, out n) && n > 0;
        }

        static void Send(HttpListenerContext ctx, int status, object body)
        {
            SendRaw(ctx, status, Json.Write(body));
        }

        static void SendRaw(HttpListenerContext ctx, int status, string json)
        {
            byte[] bytes = new UTF8Encoding(false).GetBytes(json);
            ctx.Response.StatusCode = status;
            ctx.Response.ContentType = "application/json";
            ctx.Response.Headers["X-Content-Type-Options"] = "nosniff";
            ctx.Response.ContentLength64 = bytes.Length;
            ctx.Response.OutputStream.Write(bytes, 0, bytes.Length);
            ctx.Response.Close();
        }
    }

    sealed class Options
    {
        public string CredentialsFile;
        public string PolicyDir;
        public int Port = 8091;

        public static Options Parse(string[] args)
        {
            var o = new Options();
            for (int i = 0; i + 1 < args.Length; i += 2)
            {
                switch (args[i])
                {
                    case "--credentials": o.CredentialsFile = args[i + 1]; break;
                    case "--policy-dir": o.PolicyDir = args[i + 1]; break;
                    case "--port":
                        if (!int.TryParse(args[i + 1], out o.Port) || o.Port < 1 || o.Port > 65535) return null;
                        break;
                    default: return null;
                }
            }
            return o.CredentialsFile == null || o.PolicyDir == null ? null : o;
        }
    }

    static class Json
    {
        public static string Write(object o)
        {
            return new JavaScriptSerializer().Serialize(o);
        }
    }

    static class Health
    {
        public const string ProgId = "TDApiOle80.TDConnection";

        public static Dictionary<string, object> Read()
        {
            return new Dictionary<string, object>
            {
                { "status", "UP" },
                { "bits", IntPtr.Size * 8 },
                // Registered is not the same as connectable: a client older than the server is refused at
                // connect time (19.00 client vs 20.00 server, 2026-12-01). Only an export proves the pair works.
                { "otaRegistered", Type.GetTypeFromProgID(ProgId, false) != null },
            };
        }
    }
}
