"""Prepare independently deployable, reviewed public-entity label updates."""
import argparse
import json
from pathlib import Path
import re
import unicodedata

from .audit import RULES, resolver, verify_release_rules

CATEGORIES = {'agency', 'county', 'federal', 'municipal', 'public-body', 'state', 'tribal'}


def canonical_phrase(text):
    tokens = re.findall(r'[^\W_]+', unicodedata.normalize('NFKC', text).casefold())
    return ' '.join(t for t in tokens if t != 'the')


def extend(base, approved, output):
    rows = [line.split('\t') for line in base.read_text().splitlines()]
    public = {row[0]: row for row in rows if len(row) >= 7 and row[1] in CATEGORIES}
    for update in approved['labels']:
        for label in update['labels']:
            key = canonical_phrase(label)
            if len(key) < 26 or any(c in label for c in ('|', '\t', '\r', '\n')):
                raise ValueError('An approved label must be a substantial literal name')
            candidates = {
                ident for ident, record in public.items()
                if any(canonical_phrase(name).startswith(key) for name in record[6].split('|'))
            }
            if candidates != {update['id']}:
                raise ValueError(f'Label is not uniquely supported by the registry: {label}')
            row = public[update['id']]
            if label not in row[6].split('|'):
                row[6] += '|' + label
    output.write_text('\n'.join('\t'.join(row) for row in rows) + '\n')
    with resolver(output) as bridge:
        verify_release_rules(bridge)
        from .audit import Claim
        for update in approved['labels']:
            for label in update['labels']:
                if bridge.identify(Claim(label))[0] != update['id']:
                    raise ValueError('Approved name failed canonical lookup')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('approved', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--rules', type=Path, default=RULES)
    args = parser.parse_args()
    extend(args.rules, json.loads(args.approved.read_text()), args.output)


if __name__ == '__main__':
    main()
