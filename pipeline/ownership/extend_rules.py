"""Prepare independently deployable, reviewed public-entity label updates."""
import argparse
from collections import defaultdict
from itertools import product
import json
from pathlib import Path
import re
import unicodedata

from .audit import RULES, resolver, verify_release_rules

CATEGORIES = {'agency', 'county', 'federal', 'municipal', 'public-body', 'state', 'tribal'}


def canonical_phrase(text):
    tokens = re.findall(r'[^\W_]+', unicodedata.normalize('NFKC', text).casefold())
    return ' '.join(t for t in tokens if t != 'the')


def agency_variants(public, abbreviations):
    existing = defaultdict(set)
    variants = defaultdict(set)
    for identity, row in public.items():
        for label in row[6].split('|'):
            key = canonical_phrase(label)
            existing[key].add(identity)
            if row[1] != 'agency' or len(key.split()) < 3:
                continue
            tokens = key.split()
            forms = [tokens]
            if 'and' in tokens and len(tokens) >= 4:
                forms.append([word for word in tokens if word != 'and'])
            for words in forms:
                for option in product(*[(word, *abbreviations.get(word, ())) for word in words]):
                    candidate = ' '.join(option)
                    if candidate != key and len(candidate) >= 12:
                        variants[candidate].add(identity)
    return {label: next(iter(identities)) for label, identities in sorted(variants.items())
            if len(identities) == 1 and not (existing[label] - identities)}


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
    generated = agency_variants(public, approved.get('agency_abbreviations', {}))
    for label, identity in generated.items():
        row = public[identity]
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
