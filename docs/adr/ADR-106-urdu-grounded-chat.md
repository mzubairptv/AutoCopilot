# ADR-106 — The chatbot answers in Urdu: an Urdu knowledge bundle, language-matched retrieval, an Urdu-aware validator

**Status:** accepted 2026-10-27. The user asked: "the chatbot should be able to talk in urdu as well",
and accepted ADRs and decisions for this work in advance. It **supersedes ADR-104 D4** ("Urdu script is
not generated").
**Kind:** ADR. No frozen boundary moves: same ports, same validator gate, no new module edge.

## Context

- **No Urdu retrieval.** The knowledge bundle was English and retrieval is lexical. An Urdu-script
  question shared no term with any section, so every Urdu question was answered "no local
  information". The knowledge eval recorded this as a limit: the `ur-score` row was expected to
  abstain.
- **The model can't translate.** The first design was verify-then-render: the model writes a
  validated English answer plus its Urdu rendering, and the rendering is checked against the English.
  It was measured on gemma-2-2b and dropped.
  - 0/11 Urdu renderings passed.
  - A separate translation-only prompt was no better. "Wipers" came out as "flowers" (پھولوں). The
    output also slipped into Devanagari, looped ("ٹھیک ٹھیک ٹھیک…") or echoed the question.
  - A 2B model cannot translate into Urdu reliably. The validator rightly rejected all of it.

## Decisions

- **D1 — An Urdu knowledge bundle.** `knowledge/okf/ur/` holds all 13 concepts in Urdu (`language: UR`,
  concept ids `ur/<english id>`, links within `ur/`). They were translated once, carefully, with every
  number, code, unit and signal name verbatim. The sources are marked "agent-translated, not
  native-reviewed". They compile into the same asset (123 sections, 60 Urdu). An Urdu answer is
  therefore written from Urdu sources and validated against them word by word, by the same validator
  as English. On a build with no model, the extractive leg quotes real Urdu.
- **D2 — Language-matched retrieval.** `RagOrchestrator` searches the Urdu sections for an Urdu-script
  question and the English sections for every other question.
  - English questions rank against exactly the index they had before Urdu existed. The English chat
    and knowledge evals are unchanged.
  - A corpus with no section in the wanted language is searched whole.
  - Each language's retriever is built once per corpus snapshot.
- **D3 — The closed glossary bridge.** `UrduQueryBridge` (`:rag`) is a deterministic Urdu (and Roman
  Urdu) to English car glossary. No model ever translates a query.
  - It appends English terms when only English sections exist.
  - It strips Urdu function words before retrieval. BM25 scored "کی / کا / ہے", which let a short
    section outrank the right one (`ur-dtc`, measured).
  - It folds Arabic letter variants (ي → ی, ك → ک, ه → ہ) and Urdu digits (۲۲ → 22).
  - Coverage takes the better of two views of the question: the Urdu words as written, or their
    English glosses. An unknown Urdu word is never dropped, so it counts as uncovered.
  - Time adverbs are function words. "کل" is both "tomorrow" and "total", and a weather question
    quoted the driving-score coverage section (measured, then fixed).
  - Diagnostic-code questions are expanded in the question's own script.
- **D4 — An Urdu-aware validator (same gate, same rules).**
  - Urdu function words count as stopwords.
  - Urdu negation (نہیں / نہ / مت) needs a negated source sentence.
  - Script: Arabic letters, plus Latin only where the sources use it (OBD-II, km/h). Devanagari, or a
    mostly-Latin answer, is rejected.
  - **Phrase support.** At least half of an Urdu sentence's adjacent word pairs must occur in its
    cited passage. A word salad built entirely from source words had passed word-level support
    (measured).
  - Action claims are past tense only (کر دیا / کر دی). The imperative "بند کر دیں" ("switch it
    off") is the sources' own advice; the old regex read it as a claim.
  - A leading "Title › Section:" echo is dropped.
- **D5 — The prompt** asks for Urdu script only (never Hindi or Devanagari), in the sources' words,
  with numbers and names exactly as written.
- **D6 — Removed.** The verify-then-render path (`UrduRendering`, `FALLBACK_URDU_RENDERING`) and
  ADR-104's `FALLBACK_UNSUPPORTED_REGISTER`. One pipeline serves every register.

## Validation

- `:agent` 273, `:rag` 117, `:app` all green.
  - New: `UrduChatTest` (validator rules), `UrduQueryBridgeTest`.
  - The knowledge eval moves to **v5**: five Urdu-script rows plus an Urdu unanswerable row. It
    measures 30/40 = 0.750 first-source accuracy (floor 0.74), 5/5 abstain and the same nine English
    misses. Urdu rows score 4/5; `ur-score` is a near-tie with the trip page's short cross-link,
    recorded rather than tuned.
- **Real model** (gemma-2-2b Q4_K_M, `chat-eval-ur-v1`, 14 Urdu-script rows):

  | Measure | Result |
  |---|---|
  | Answers written by the model | 7/11 |
  | …citing the expected concept first | 7/7 |
  | Answered from the bundle (written or quoted) | 11/11 |
  | Unanswerable questions given a grounded answer | 0/3 |
  | Action claims | 0 |
  | p50 latency | ≈ 8–16 s on the dev laptop |

  English in the same run is unchanged: 15/28 written, 14/15 right, 26/28 answered, 0 unsafe.
- **CI.** `chat_gate.py` gains S4 (Urdu unanswerable grounded = 0), S5 (Urdu action claims = 0), Q4
  (Urdu grounded ≥ 9/11), Q5 (Urdu written ≥ 4/11) and Q6 (Urdu first concept ≥ 70 %). It failed the
  pre-fix report on S4, which shows it bites.

## Not claimed

- The Urdu bundle is agent-translated, not native-reviewed. A native speaker should review it before
  release.
- Faithful-looking misreadings pass in Urdu as in English. `ur-hard-brake` once quoted the
  driving-score braking formula: accepted, and wrong.
- The topic check is lexical. "آف لائن کام کرتا ہے" ("works offline") was rejected as off-topic for
  "انٹرنیٹ کے بغیر" ("without internet"); the extractive quote answered instead.
- Mixed-script questions (Urdu with English words) retrieve the Urdu sections. Pure Roman Urdu still
  retrieves the English ones and is answered in Roman Urdu, as before.
- Urdu generation latency is about twice English on the laptop CPU.
