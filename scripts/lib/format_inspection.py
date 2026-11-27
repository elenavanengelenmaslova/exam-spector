"""Formats one GET /v1/inspections/{id} response for the inspection demo (stdin -> stdout).

Prints only what the API returned to the caller, in reading order:
  1. the review of the submitted question (feedback per dimension),
  2. the suggested improved version, complete, with what changed and why,
  3. the revalidation of that version,
  4. the verdict ExamSpector computed in Kotlin (FinalVerdictPolicy) from the tool results, never the
     agent's own claim.
"""
import json
import sys
import textwrap

WIDTH = 100
RULE = "-" * 72


def wrap(text, indent):
    """Wraps with a hanging indent, so a label such as 'why: ' appears on the first line only."""
    hang = " " * len(indent)
    return textwrap.fill(" ".join(str(text).split()), width=WIDTH, initial_indent=indent, subsequent_indent=hang)


def answer_key(question):
    ids = [o["id"] for o in (question or {}).get("options", []) if o.get("isCorrect")]
    return ", ".join(ids) or "none"


def feedback(review):
    """Full per-dimension feedback: verdict, confidence, evidence basis, explanation, suggestions."""
    found = (review or {}).get("assessments", [])
    if not found:
        print("    (no review of this question was returned)")
        return
    for a in found:
        conf = a.get("confidence")
        meta = [a.get("evidenceBasis", "")]
        if conf is not None:
            meta.append("confidence {:.2f}".format(conf))
        print("  {}: {}   ({})".format(a.get("dimension", "?"), a.get("verdict", "?"), ", ".join(m for m in meta if m)))
        if a.get("explanation"):
            print(wrap(a["explanation"], "      "))
        for s in a.get("suggestions") or []:
            text = (s.get("message") or s.get("text")) if isinstance(s, dict) else s
            if text:
                print(wrap(text, "      > suggestion: "))
        print()


def verdicts(review):
    for a in (review or {}).get("assessments", []):
        print("    {:32s} {}".format(a.get("dimension", "?"), a.get("verdict", "?")))


def full_question(q):
    print(wrap(q.get("stem", ""), "  "))
    for o in q.get("options", []):
        mark = "*" if o.get("isCorrect") else " "
        print(wrap(o.get("text", ""), "  {} {}) ".format(mark, o.get("id", "?"))))
        if o.get("explanation"):
            print(wrap(o["explanation"], "        why: "))


d = json.load(sys.stdin)
if d.get("status") != "COMPLETED":
    print("Status: {}  failure: {}  stop: {}".format(d.get("status"), d.get("failureReason"), d.get("stopReason")))
    sys.exit(0)

r = d.get("report") or {}

print(RULE)
print("1. REVIEW OF YOUR QUESTION   (your answer key: {})".format(answer_key(r.get("original"))))
print(RULE)
feedback(r.get("review"))

p = r.get("proposal")
if p:
    print(RULE)
    print("2. SUGGESTED IMPROVED VERSION   (proposed answer key: {}; * marks the correct option)".format(
        answer_key(p.get("question"))))
    print(RULE)
    full_question(p.get("question") or {})
    print()
    explained = r.get("changes") or []
    if explained:
        print("  What changed, and why (agent's explanation):")
        for c in explained:
            print(wrap("{}: {}".format(c.get("target"), c.get("what")), "    - "))
            if c.get("why"):
                print(wrap(c["why"], "        because: "))
    diff = (p.get("diff") or {}).get("changes") or []
    print("  Verified diff (computed by ExamSpector): {} field(s) differ from your original".format(len(diff)))
    cites = p.get("citations") or []
    if cites:
        print("  Evidence cited (only chunks actually fetched):")
        for c in cites:
            print(wrap("{}: {}".format(c.get("chunkId", "?"), c.get("supports", "")), "    - "))
    else:
        print("  Evidence cited: none")
    print()
    print(RULE)
    print("3. REVALIDATION OF THE IMPROVED VERSION")
    print(RULE)
    rv = p.get("revalidation") or {}
    structure = (rv.get("structural") or {}).get("type", "").rsplit(".", 1)[-1] or "n/a"
    print("  Structure: {}   complete review: {}".format(structure, rv.get("complete")))
    verdicts(rv.get("review"))
else:
    print("No improved version proposed: nothing needed repair.")

print()
print(RULE)
print("VERDICT: {}   (computed in Kotlin from the tool results; attempts: {})".format(
    r.get("verdict"), r.get("attempts") if r.get("attempts") is not None else 0))
print("Your original question is returned unchanged.")
unresolved = r.get("unresolvedFindings") or []
system = [f for f in unresolved if f.get("reason") != "agent-reported"]
agent = [f for f in unresolved if f.get("reason") == "agent-reported"]
if system:
    print("Unresolved (recorded by ExamSpector):")
    for f in system:
        print(wrap("{}  [{}]".format(f.get("finding"), f.get("reason")), "  - "))
if agent:
    print("Problems the agent noted in your original:")
    for f in agent:
        print(wrap(f.get("finding", ""), "  - "))
