"""Write deterministic, offline fixtures and the Python reference outputs for the Java builder."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import model
from tests.test_model import NOW, corpus, title


def fixture(count):
    library, details = [], {}

    def add(kind, *, lang='ta', date='2015-01-01', has_details=True, **entry):
        i = len(library) + 1
        key = f'{kind}:{i}'
        library.append(dict(key=key, kind=kind, id=i, at=i, **entry))
        if has_details:
            d = title(key, lang, [18, 30 + i % 3, 300 + i], [11, 12, 13, 14, 100 + i, 999], date, keywords=[9, 400 + i])
            d['credits']['cast'][0]['name'] = 'Léa "Lee"'
            d['credits']['crew'] = [{'id': 42, 'job': 'Director', 'name': 'Director'},
                                    {'id': 43, 'job': 'Producer', 'name': 'Not a director'}]
            d['created_by'] = [{'id': 44, 'name': 'Creator'}]
            details[key] = d

    add('movie', rating=10, watchlist=True)
    add('tv', rating=8, lang='sv')
    add('movie', rating=7, favorite=True)
    add('tv', rating=6, lang='en')
    add('tv', rating=4)
    add('movie', rating=2, lang='ml')
    add('movie', rating=0.5)
    add('tv', favorite=True, date=None)
    add('movie', watchlist=True, lang='en')
    add('movie', rating=10, has_details=False)
    add('movie', lang='en')
    for i in range(count - 8):
        add('movie' if i % 2 else 'tv', rating=(10, 8, 4)[i % 3])
    background = corpus(35)
    background['movie:1'] = details['movie:1']
    return dict(library=library, details=details, corpus=background, now=NOW)


folder = Path(sys.argv[1])
fixtures = [fixture(n) for n in (12, 40)]
expected = [model.build_profile(c['library'], c['details'], c['corpus'], c['now']) for c in fixtures]
assert [p['rated'] for p in expected] == [12, 40]
for name, data in [('taste-fixture', fixtures), ('taste-expected', expected)]:
    (folder / f'{name}.json').write_text(json.dumps(data, ensure_ascii=False), encoding='utf-8')
