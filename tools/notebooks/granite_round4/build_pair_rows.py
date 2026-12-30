"""Builds pair_rows.jsonl from pair_topics.py: round 4's grounded-answer rows where two sources share the question's key word.

Added to round 3's chat_rows.jsonl, which stays as it is. GraniteRound3ChatRowsTest checks both files against the app.
Run: python tools/notebooks/granite_round4/build_pair_rows.py
"""
import json, random, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE if (HERE / 'chat_rows.jsonl').exists() else HERE.parent / 'granite_round3'
sys.path.insert(0, str(HERE))
from pair_topics import PAIRS

old = [json.loads(l) for l in open(BASE / 'chat_rows.jsonl', encoding='utf-8')]
SYSTEM = {r['language']: r['system'] for r in old}     # the app's own chat instructions, one per language
rng = random.Random(20261230)
VARIANTS = 4                                           # the asked-for source stands at different numbers
rows = []
for pair in PAIRS:
    for topic, other in (pair, pair[::-1]):
        for language, pairs in (('EN', topic[5]), ('UR_SCRIPT', topic[6]), ('ROMAN_UR', topic[7])):
            title, text = (3, 4) if language == 'UR_SCRIPT' else (1, 2)
            for question, answer in pairs:
                for v in range(VARIANTS):
                    sources = [topic, other] + ([rng.choice([t for p in PAIRS if p is not pair for t in p])] if v >= 2 else [])
                    rng.shuffle(sources)
                    if v < 2 and sources.index(topic) != v:
                        sources.reverse()
                    passages = [{'title': t[title], 'text': t[text]} for t in sources]
                    user = 'Sources:\n' + ''.join(f"[{n}] {p['title']}: {p['text']}\n" for n, p in enumerate(passages, 1)) + f'\nQuestion: {question}'
                    rows.append({'template': f'pair/{pair[0][0]}', 'kind': 'answer', 'language': language, 'question': question, 'passages': passages,
                                 'system': SYSTEM[language], 'user': user, 'response': answer.replace('{c}', f'[{sources.index(topic) + 1}]')})
            # Only the look-alike is there: its answer would be wrong, so the right one is "not in the sources".
            question, passages = pairs[0][0], [{'title': other[title], 'text': other[text]}]
            rows.append({'template': f'pair/{pair[0][0]}', 'kind': 'absent', 'language': language, 'question': question, 'passages': passages,
                         'system': SYSTEM[language], 'user': f"Sources:\n[1] {passages[0]['title']}: {passages[0]['text']}\n\nQuestion: {question}",
                         'response': 'NOT_IN_SOURCES'})
rng.shuffle(rows)
(HERE / 'pair_rows.jsonl').write_text(''.join(json.dumps(r, ensure_ascii=False) + '\n' for r in rows), encoding='utf-8', newline='\n')
print(len(rows), 'pair rows,', sum(r['kind'] == 'absent' for r in rows), 'absent')
