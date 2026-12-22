#!/usr/bin/env python3
"""
Is docs/panel-config.md consistent with docs/panel-config.schema.json? (ci.yml)

    tools/check_config_docs.py

- each page type of the schema has a section and a place in the gallery, and the section's first ```json block is a
  complete page the schema takes;
- which panel a member is for: the tables' column "Panel" says the same as the schema's marks ("x-esp32",
  "x-nspanel-pro", "x-panels"), and so does a page type's line "*Panels: ...*";
- every picture and every link within the file exists.

Needs jsonschema (pip). The pictures: esp32/tools/screenshots.mjs (NSPanel), android/tools/pro_screenshots.py (NSPanel Pro).
"""

import json
import pathlib
import re
import sys

import jsonschema

ROOT = pathlib.Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs/panel-config.md"
# what the column "Panel" and a line "*Panels: ...*" may say, and the schema's mark for it
SAYS = ("all", "NSPanel", "NSPanel Pro", "NSPanel, Pro Gen2")
# the tables (a section, its how-manieth table of members) and the schema's definition each describes
TABLES = {("Display", 0): "display", ("Display", 1): "screen", ("Home screen", 0): "home", ("buttons", 0): "button",
          ("image", 0): "page:image"}


def slug(text):
    """A heading's anchor, as GitHub makes it."""
    return re.sub(r"[^\w\- ]", "", text.replace("`", "").lower()).replace(" ", "-")


def mark(node):
    """Which panels the schema says a member or a page type is for, in the file's words."""
    if node.get("x-esp32"):
        return "NSPanel"
    if node.get("x-nspanel-pro"):
        return "NSPanel Pro"
    return "NSPanel, Pro Gen2" if node.get("x-panels") == ["nspanel", "pro-gen2"] else "all"


def main():
    errors = []
    schema = json.loads((ROOT / "docs/panel-config.schema.json").read_text())
    takes = jsonschema.Draft202012Validator(schema)
    page = schema["$defs"]["page"]
    types = {c["if"]["properties"]["type"]["const"]: c["then"] for c in page["allOf"]
             if "const" in c.get("if", {}).get("properties", {}).get("type", {})}
    text = SOURCE.read_text()
    plain = re.sub(r"^ *```.*?^ *```", "", text, flags=re.M | re.S)   # without the code: a # there is no heading

    anchors = {slug(h) for h in re.findall(r"^#{1,6} +(.*)", plain, re.M)}
    links = re.findall(r"\]\(#([^)]*)\)", plain) + re.findall(r'href="#([^"]*)"', plain)
    errors += [f"a link to #{a}, which is not there" for a in sorted(set(links) - anchors)]
    errors += [f"the picture {p} is missing" for p in sorted(set(re.findall(r'src="([^":]+)"', plain)))
               if not (SOURCE.parent / p).exists()]

    found = {}
    for body in re.split(r"^(?=#{2,3} )", text, flags=re.M)[1:]:
        title = body.split("\n", 1)[0].lstrip("# ")
        kind = (re.match(r"`(\w+)`", title) or [None, title])[1]
        found[kind] = body, title
        tables = re.findall(r"(?:^\|.*\n)+", body, re.M)
        members = [t for t in tables if re.match(r"\| (Member|Key) \|", t)]
        for i, table in enumerate(members):
            rows = [[c.strip() for c in re.split(r"(?<!\\)\|", r)[1:-1]] for r in table.strip().split("\n")]
            says = {}
            if "Panel" in rows[0]:
                at = rows[0].index("Panel")
                for r in rows[2:]:
                    for name in re.findall(r"`([^`]+)`", r[0]):
                        says[name] = r[at]
                        if r[at] not in SAYS:
                            errors.append(f'{title}: `{name}`: panel "{r[at]}", not one of: {"; ".join(SAYS)}')
            name = TABLES.get((kind, i))
            if name:
                props = types[name[5:]]["properties"] if name.startswith("page:") else schema["$defs"][name]["properties"]
                for k, v in props.items():
                    want = mark(v) if isinstance(v, dict) else "all"
                    if says.get(k, "all") != want:
                        errors.append(f'{title}: `{k}` is for "{says.get(k, "all")}" in the file, for "{want}" in the schema')
    for want in {k for k, _ in TABLES} - set(found):
        errors.append(f"no section {want}")

    for kind in page["properties"]["type"]["enum"]:
        if kind not in found:
            errors.append(f"the page type {kind} has no section")
            continue
        body, title = found[kind]
        if f'href="#{slug(title)}"' not in text:
            errors.append(f"the page type {kind} is not in the gallery")
        said = re.search(r"^\*Panels: (.*)\*$", body, re.M)
        if (said[1] if said else "all") != mark(types.get(kind, {})):
            errors.append(f"{title}: its line Panels does not say what the schema does")
        example = re.search(r"^```json\n(.*?)^```", body, re.M | re.S)
        try:
            one = json.loads(example[1]) if example else {}
        except ValueError:
            one = {}
        if one.get("type") != kind or next(takes.iter_errors({"version": 1, "pages": [one]}), None):
            errors.append(f"{title}: the first example is no complete {kind} page the schema takes")

    if errors:
        sys.exit("docs/panel-config.md:\n  " + "\n  ".join(errors))
    print(f"docs/panel-config.md: consistent ({len(page['properties']['type']['enum'])} page types)")


if __name__ == "__main__":
    main()
