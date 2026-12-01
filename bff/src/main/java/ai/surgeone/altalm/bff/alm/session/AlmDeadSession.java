package ai.surgeone.altalm.bff.alm.session;

import java.util.Locale;

/**
 * Whether an ALM answer means <em>the session that sent it is dead</em> — the one test every client
 * that borrows from {@link AlmSessionPool} applies before deciding to release or drop.
 *
 * <p>Two shapes, both seen:
 * <ul>
 *   <li><strong>401</strong> — an expired or refused session (and a write without XSRF, probe 13).</li>
 *   <li>⚠️ <strong>403 {@code qccore.general-error} "Token invalid! Please re-authenticate."</strong>
 *       (2026-12-01, live): after the BFF sat idle for a few hours, one of two pooled sessions answered
 *       every read this way while the other kept working, so the grid failed on alternate requests —
 *       a released dead session goes straight back to the next caller. Matched on the title, because
 *       a 403 is otherwise a <em>permission</em> answer (BPT components, probe 11) and dropping a
 *       healthy session for it would only churn logins.</li>
 * </ul>
 *
 * <p>Dropping, never logging out: logout ends the API key's whole authentication, every pooled
 * session with it (probe 13).
 */
public final class AlmDeadSession {

    private AlmDeadSession() {
    }

    /**
     * @param status the HTTP status ALM answered
     * @param body   its body, possibly null
     * @return true when the session must be dropped rather than returned to the pool
     */
    public static boolean answered(int status, String body) {
        if (status == 401) {
            return true;
        }
        if (status != 403 || body == null) {
            return false;
        }
        String b = body.toLowerCase(Locale.ROOT);
        return b.contains("token invalid") || b.contains("re-authenticate");
    }
}
