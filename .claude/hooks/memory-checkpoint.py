"""Stop hook: checkpoint persistent memory before a compact can lose it.

Claude Code compacts a long conversation on its own, including while the session sits idle
(`idleCompaction`). A Stop hook runs exactly when a turn ends and the session goes idle, so this
one reads the context size from the transcript and, once it is large, blocks the stop ONCE with an
instruction to update the memory files and SESSION-STATE.md. It nudges again only after the context
has grown by another step, so a long session is checkpointed repeatedly but never looped.

Tunables (env vars): ALTALM_MEMORY_NUDGE_AT (tokens, default 150000) and
ALTALM_MEMORY_NUDGE_STEP (default 100000).
"""
import json
import os
import sys

FIRST = int(os.environ.get("ALTALM_MEMORY_NUDGE_AT", "150000"))
STEP = int(os.environ.get("ALTALM_MEMORY_NUDGE_STEP", "100000"))


def context_tokens(transcript_path):
    """Prompt size of the latest assistant message — what the next request will carry."""
    last = 0
    with open(transcript_path, encoding="utf-8") as fh:
        for line in fh:
            try:
                entry = json.loads(line)
            except ValueError:
                continue
            if entry.get("type") != "assistant":
                continue
            usage = (entry.get("message") or {}).get("usage") or {}
            total = (usage.get("input_tokens", 0) + usage.get("cache_read_input_tokens", 0)
                     + usage.get("cache_creation_input_tokens", 0))
            if total:
                last = total
    return last


def main():
    data = json.load(sys.stdin)
    if data.get("stop_hook_active"):
        return  # this stop already follows one of our nudges
    transcript = data.get("transcript_path") or ""
    if not os.path.isfile(transcript):
        return
    tokens = context_tokens(transcript)

    state_path = os.path.join(os.path.dirname(transcript), "memory-checkpoint-state.json")
    try:
        with open(state_path, encoding="utf-8") as fh:
            state = json.load(fh)
    except (OSError, ValueError):
        state = {}
    session = data.get("session_id", "")
    nudged_at = state.get(session, 0)

    # After a compact the context shrinks: re-arm so the next growth gets a fresh nudge.
    if tokens < nudged_at:
        nudged_at = 0
    due = tokens >= FIRST and (nudged_at == 0 or tokens >= nudged_at + STEP)
    state[session] = tokens if due else nudged_at
    with open(state_path, "w", encoding="utf-8") as fh:
        json.dump(state, fh)
    if not due:
        return

    memory_dir = os.path.join(os.path.dirname(transcript), "memory")
    print(json.dumps({
        "decision": "block",
        "reason": (
            f"Memory checkpoint: the context is ~{tokens // 1000}k tokens and may be compacted "
            "while idle. Before stopping, update persistent memory so nothing is lost: "
            f"(1) the memory files in {memory_dir} (progress, decisions taken, open questions, "
            "environment state; keep MEMORY.md's index in sync), and (2) "
            "docs/research/SESSION-STATE.md if repo state changed. Only record what is new since "
            "the last checkpoint; if nothing is, say so in one line. Then stop."
        ),
    }))


if __name__ == "__main__":
    try:
        main()
    except Exception:  # a checkpoint helper must never break a session
        pass
