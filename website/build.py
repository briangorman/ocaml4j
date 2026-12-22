#!/usr/bin/env python3
"""Builds the ocaml4j documentation website: static HTML with no dependencies beyond Python 3.

    website/build.py [OUT]        # default OUT: website/_site

Each page is an HTML fragment in pages/ whose first line is `<!-- title: TITLE -->`. The build
wraps it in template.html with the navigation below, gives every <h2>/<h3> an id, builds the
page's table of contents from its <h2>s, and checks every link between pages (file and anchor).
Open OUT/index.html, or serve OUT with any static web server (GitHub Pages, `python3 -m http.server`).
"""
import html
import re
import shutil
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
out = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else here / "_site"

# (group, [(page, nav label)]) in reading order
NAV = [
    ("Introduction", [
        ("index", "Overview"),
        ("rationale", "Use cases"),
        ("getting-started", "Getting started"),
    ]),
    ("Using ocaml4j", [
        ("projects", "Projects: ocamlj"),
        ("single-programs", "Single programs"),
        ("java-interop", "Calling Java"),
        ("ocaml-from-java", "OCaml from Java"),
        ("c-libraries", "C libraries"),
        ("editors", "Editors"),
        ("packaging", "Packaging and deployment"),
    ]),
    ("Examples", [
        ("examples", "Example projects"),
    ]),
    ("How it works", [
        ("architecture", "Architecture"),
        ("compiler", "The compiler: ocamljc"),
        ("interpreter", "The bytecode interpreter"),
        ("runtime", "The shared runtime"),
        ("toolchain", "Bootstrap and self-hosting"),
    ]),
    ("Status", [
        ("compatibility", "Compatibility and testing"),
        ("performance", "Performance"),
    ]),
    ("Reference", [
        ("reference", "Commands and configuration"),
        ("development", "Developing ocaml4j"),
    ]),
]
ORDER = [p for _, items in NAV for p, _ in items]
LABEL = {p: label for _, items in NAV for p, label in items}


def slug(text):
    text = re.sub(r"<[^>]+>", "", html.unescape(text)).lower()
    return re.sub(r"[^a-z0-9]+", "-", text).strip("-")


def add_ids(body):
    # explicit ids win; generated ones avoid them
    seen = set(re.findall(r'<h[23][^>]*\bid="([^"]+)"', body))

    def fix(m):
        level, attrs, inner = m.group(1), m.group(2), m.group(3)
        idm = re.search(r'id="([^"]+)"', attrs)
        if idm:
            ident = idm.group(1)
        else:
            ident = base = slug(inner)
            n = 2
            while ident in seen:
                ident, n = f"{base}-{n}", n + 1
            seen.add(ident)
            attrs = f' id="{ident}"' + attrs
        return f'<h{level}{attrs}>{inner}<a class="anchor" href="#{ident}" aria-label="Link to this section">#</a></h{level}>'

    return re.sub(r"<h([23])([^>]*)>(.*?)</h\1>", fix, body, flags=re.S)


def toc(body):
    items = re.findall(r'<h2 id="([^"]+)"[^>]*>(.*?)<a class="anchor"', body, re.S)
    if len(items) < 2:
        return ""
    lis = "\n".join(f'<li><a href="#{i}">{re.sub(r"<[^>]+>", "", t).strip()}</a></li>' for i, t in items)
    return f'<nav class="toc" aria-label="On this page"><h2>On this page</h2><ul>{lis}</ul></nav>'


def nav(current):
    parts = []
    for group, items in NAV:
        current_attr = ' aria-current="page"'
        lis = "".join(
            f'<li><a href="{p}.html"{current_attr if p == current else ""}>{html.escape(label)}</a></li>'
            for p, label in items)
        parts.append(f'<div class="nav-group"><h2>{html.escape(group)}</h2><ul>{lis}</ul></div>')
    return "\n".join(parts)


def pager(current):
    i = ORDER.index(current)
    prev = f'<a class="prev" href="{ORDER[i-1]}.html"><span>Previous</span>{html.escape(LABEL[ORDER[i-1]])}</a>' if i > 0 else "<span></span>"
    nxt = f'<a class="next" href="{ORDER[i+1]}.html"><span>Next</span>{html.escape(LABEL[ORDER[i+1]])}</a>' if i + 1 < len(ORDER) else "<span></span>"
    return f'<nav class="pager" aria-label="Pages">{prev}{nxt}</nav>'


def main():
    template = (here / "template.html").read_text()
    pages = {}
    for name in ORDER:
        src = (here / "pages" / f"{name}.html").read_text()
        m = re.match(r"<!--\s*title:\s*(.*?)\s*-->\n", src)
        if not m:
            sys.exit(f"pages/{name}.html: first line must be <!-- title: ... -->")
        pages[name] = (m.group(1), add_ids(src[m.end():]))
    extra = sorted(p.stem for p in (here / "pages").glob("*.html") if p.stem not in pages)
    if extra:
        sys.exit(f"pages not in NAV: {', '.join(extra)}")

    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    shutil.copy(here / "style.css", out / "style.css")
    for name, (title, body) in pages.items():
        page = (template
                .replace("{{browser_title}}", "ocaml4j · OCaml on the JVM" if name == "index" else html.escape(title) + " · ocaml4j")
                .replace("{{title}}", html.escape(title))
                .replace("{{nav}}", nav(name))
                .replace("{{toc}}", toc(body))
                .replace("{{body}}", body)
                .replace("{{pager}}", pager(name)))
        (out / f"{name}.html").write_text(page)

    # every link between pages must name an existing page and, with a fragment, an existing id
    ids = {f"{n}.html": set(re.findall(r'id="([^"]+)"', (out / f"{n}.html").read_text())) for n in pages}
    errors = []
    for n in pages:
        for href in re.findall(r'href="([^"]+)"', (out / f"{n}.html").read_text()):
            if re.match(r"[a-z]+:", href) or href == "style.css":
                continue
            file, _, frag = href.partition("#")
            file = file or f"{n}.html"
            if file not in ids:
                errors.append(f"{n}.html: link to missing page {href}")
            elif frag and frag not in ids[file]:
                errors.append(f"{n}.html: link to missing anchor {href}")
    if errors:
        sys.exit("\n".join(errors))
    print(f"{len(pages)} pages in {out}")


if __name__ == "__main__":
    main()
