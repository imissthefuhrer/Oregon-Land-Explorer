"""Pairwise projection of PropertyDetails.kt at signed v0.9.4 (08e4902)."""
import json
import re
from pathlib import Path

DATA = json.loads(Path(__file__).with_name("v094-data.json").read_text())
COUNTIES = {name.lower() for name in DATA["county"]}
PUBLIC = set(DATA["public"]) | set(DATA["federal"].values()) | set(DATA["oregon"].values())
PRIVATE = re.compile(r" (llc|llp|inc|incorporated|corp|corporation|ltd)$")
GOVERNMENT = re.compile(r"^(city of |town of |county of |(?:us|usdi) (?:bureau|department|army|coast guard|fish and wildlife service|general services administration|national park service)\b|oregon (?:state )?(?:department|board)\b)|\b(?:school|sanitary|conservation) dist(?:rict)?\b")


def normalize(name):
    return re.sub(r" +", " ", re.sub(r"[^a-z0-9 ]", " ", str(name or "").lower().replace("&", " and "))).strip()


def usable(name):
    return normalize(name) not in {"", "not available", "unknown", "withheld", "null", "na", "none"}


def identity(name):
    original = normalize(name)
    words = {"dept": "department", "rec": "recreation", "recre": "recreation"}
    candidate = re.sub(r"\b(dept|rec|recre|admin|adm)\b", lambda m: words.get(m[0], "administration"), original)
    state = re.sub(r"^(?:state of (?:oregon|or)|oregon state of|oregon state|oregon|or) ", "", candidate)
    federal = re.sub(r"^(?:united states(?: of america)?|u s(?: a| d i)?|usa|usdi|us) ", "", candidate)
    county = original.removeprefix("county of ").removesuffix(" county of")
    matched = DATA["oregon"].get(state) or DATA["federal"].get(candidate) or DATA["federal"].get(federal)
    if matched:
        return matched
    municipal = {f"{city} city of": f"city of {city}" for city in DATA["municipal"]}
    municipal["butte falls town of"] = "town of butte falls"
    if original in municipal:
        return municipal[original]
    if county != original and county in COUNTIES:
        return county + " county"
    if original == "oregon state parks":
        return "oregon parks and recreation department"
    if original == "oregon state of":
        return "state of oregon"
    if state != candidate and state == "department of energy":
        return "oregon department of energy"
    if original in {"usa", "u s a", "united states of america"}:
        return "united states"
    if original in {"usda", "u s d a"} or federal != candidate and federal == "department of agriculture":
        return "us department of agriculture"
    if federal != candidate and federal == "department of energy":
        return "us department of energy"
    return original


def kind(owner, classification="", state_inventory=False):
    value = identity(owner)
    if classification.lower() in {"public", "private"}:
        return classification.lower()
    if state_inventory or value in PUBLIC or GOVERNMENT.search(value) or value.removesuffix(" county") in COUNTIES and value.endswith(" county"):
        return "public"
    if value in {"private", "portland general electric"} or PRIVATE.search(value):
        return "private"
    return "unknown"


def conflicts(left, right, left_kind, right_kind, assessor=False):
    if not right or (not left and not assessor):
        return False
    names_differ = (left is not None and identity(right) != "private" and
                    (assessor or identity(left) != "private") and identity(left) != identity(right))
    kinds_differ = left_kind != "unknown" and right_kind != "unknown" and left_kind != right_kind
    return names_differ or kinds_differ
