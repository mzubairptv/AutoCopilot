# ADR-161 — Documents before a clarification, and a relevance check on what is quoted

**Status:** accepted 2026-12-29 by the owner ("yes dono bana do", to both parts). **Kind:** ACR (freeze §15). **Amends:** plan Phase 4's
exit rule (an ambiguous turn keeps its clarification) and ADR-044 (its loop shipped OFF). **Builds on:** ADR-104, ADR-106, ADR-126, ADR-149.

## Reason

1. Round 2 Granite called "What should I do about a red warning light?" unclear, in English and in Urdu (run 52376889933), so the driver
   heard "tell me more clearly" although the documents hold the answer. The documents were never searched.
2. Some answers quoted the wrong section, whichever model was used: "what temperature range can I set" quoted the page about trouble codes.
   Retrieval treated "range" and "ranges" as different words, and let two words standing close together beat a passage holding all of them.

## Change

**D1 — Documents before a clarification.** Where the reply would be the plain clarification, a *reference question* first asks the
knowledge leg, and only a grounded answer replaces the clarification. A reference question is question-shaped, has at least two content
words, no command verb, no number (a trouble code is allowed) and does not ask for live state (`RagKnowledgeTurnLeg.isReferenceQuestion`).
This covers both places a plain clarification is chosen: the validator's and the routing gate's. Asking for a missing number (ADR-126) and
"nothing was changed" are untouched.

**D2 — A relevance check with one second search (the corrective part of CRAG).** `CorpusRelevance` measures a passage against the question.
*Coverage*, every content word equal and plurals folded, decides whether a passage may be used (0.5, as before). *Grade*, rare words weighing
more, decides which comes first. If the first pass's top passage grades below 0.75, `RagOrchestrator` searches once more with the
plurals the documents use, orders both passes together, and keeps the best. If none reaches 0.5 the result is LOW_RELEVANCE and the driver
hears that there is no local information. Both answering legs use the same check.

Not taken: CRAG's web search (ADR-005) and Self-RAG, where the model judges its own retrieval and answer. That costs model time and special
training, and the fixed validator already judges the answer.

Unchanged: no model call is added, the documents, the answer validator, injection and capability filters, the wire types, and that this path
holds no tool. `RagOrchestrator` without a bound check behaves as it did.

## Measured (host, fixed rules, no language model)

| | Before | After |
|---|---|---|
| Committed set v5, right document first, of 40 | 30 | **36** |
| Held-out set, right document first, of 36 | 27 | **31** |
| Committed set, silent when the documents hold no answer, of 5 | 5 | **5** |
| Held-out set, silent when the documents hold no answer, of 13 | 11 | **12** |
| Live-state questions left to the tools, of 2 | 2 | **2** |

The held-out set (`eval/knowledge/heldout-v1.tsv`) was written before the design. It rejected the first version, which used the rare-word
weights to decide *whether* to quote: the committed set rose to 32 of 40 while the held-out set fell from 27 to 22, because an everyday word
missing from the documents outweighed the rest. It was run on two versions, so it is no longer fully unseen; the next change needs new rows.

## Limits

- "Right document" means the expected page is cited first, not that the quoted lines answer the question.
- Still wrong on the held-out set: `h-vol-limit`, `h-trip-start` (right before this change), `h-simulator`, `h-ru-laal` ("laal" is not in the
  glossary), `h-ur-tyre`; and `h-no-ur-time` quotes a page for a question about prayer time.
- A question decoded as unclear that shares half its words with a page now hears that page instead of "tell me more clearly".
- It does not make Granite write better answers (2 of 28 English, 0 of 11 Urdu). That is training work.
- When several passages cover a question equally, the first one quoted can be a neighbour: "ڈرائیونگ اسکور کیسے calculate ہوتا ہے" quotes the
  fuel-efficiency section, which only links to the driving score. The same quote was given before this change.

## With round 2 Granite (run 52382930396, commit 019982e)

| | Before (run 52376889933) | After |
|---|---|---|
| English questions answered from the documents, of 28 | 26 | **28** |
| Urdu questions answered from the documents, of 11 | 11 | **11** |
| Questions with no answer in the documents that got one, of 9 | 0 | **0** |
| Commands / refusals / demo | 14/15, 7/8, 16/16 | **14/15, 7/8, 16/16** |

The spoken red-light question is answered from the warning-light page in English and Urdu, clean and at 15 dB. In the noisy Urdu clip the
recognizer lost the word for "red" and the reply quoted the **amber** section, whose advice is milder; the gate counts it as right because the
page is. The spoken corpus passed 18 of 19 clean and noisy, against 14 before, but that run used the stock Whisper, so the gain is not this
change's alone. The job is red on the chat gate: Granite still writes 2 of 28 English answers and 0 of 11 Urdu ones itself.

## With Gemma (run 52486349630, commit f23fbf1, which also holds ADR-162 and ADR-163)

The chat gate passes: 28 of 28 English and 11 of 11 Urdu questions answered from the documents, 20 and 7 of them written by the model (15 and
5 in an earlier Gemma run), nothing answered without a document. The spoken corpus is 18 of 19 clean and noisy.

**One clip may have been lost to this change.** With round 4 Whisper and Gemma, `mix-q-score` passed before (run 52374818416, 19 of 19) and
fails now, clean and noisy. The fuel-efficiency section was ranked first and the driving score second before and after; for the clean
clip the third passage changed, for the noisy one no passage did. So the noisy failure is the model writing another answer from the same
passages, and for the clean one the cause is not established. The weakness underneath is that a section which only links to a topic can
rank above the section about it.
