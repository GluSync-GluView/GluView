"""Checks that every documentation page exists in English (PAGE.md) and in Portuguese (PAGE.pt-BR.md).
Spanish (PAGE.es.md) is optional, page by page.

For each page: a link near the top to every language it exists in, the same structure as the English page
(headings, tables, lists, code blocks and images), links that stay in the page's language, and relative
links and anchors that exist. It does not judge the translation itself.

Usage, from anywhere in the repository: python tools/check-docs-languages.py
"""
import os
import re
import subprocess
import sys

LANGUAGES = {"": "English", "pt-BR": "Portuguese", "es": "Spanish"}
REQUIRED = ("", "pt-BR")
NO_PAIR = (".github/",)  # GitHub reads a single file here; the issue forms have one file per language


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, encoding="utf-8", check=True).stdout


def split(page):
    """docs/faq.es.md -> ("docs/faq", "es"); docs/faq.md -> ("docs/faq", "")."""
    base = page[: -len(".md")]
    for code in LANGUAGES:
        if code and base.endswith("." + code):
            return base[: -len(code) - 1], code
    return base, ""


def version(base, code):
    return f"{base}.{code}.md" if code else f"{base}.md"


def read(path):
    with open(path, encoding="utf-8-sig") as f:
        return f.read()


def without_code(text):
    return re.sub(r"^```.*?^```", "", text, flags=re.S | re.M)


def slug(heading):
    heading = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", heading)
    heading = re.sub(r"[`*]", "", heading).strip().lower()
    return "".join(c for c in heading if c.isalnum() or c in " -_").replace(" ", "-")


def anchors(path):
    seen, out = {}, set()
    for heading in re.findall(r"^#{1,6} (.+)$", without_code(read(path)), flags=re.M):
        key = slug(heading)
        count = seen.get(key, 0)
        seen[key] = count + 1
        out.add(f"{key}-{count}" if count else key)
    return out


def links(text):
    text = without_code(text)
    return re.findall(r"\]\(([^)\s]+)\)", text) + re.findall(r'(?:src|href)="([^"]+)"', text)


def structure(text):
    body = without_code(text)
    return {
        "headings": [len(h) for h in re.findall(r"^(#{1,6}) ", body, flags=re.M)],
        "table rows": len(re.findall(r"^\|", body, flags=re.M)),
        "list items": len(re.findall(r"^ *(?:-|\d+\.) ", body, flags=re.M)),
        "code blocks": len(re.findall(r"^```", text, flags=re.M)),
        "images": len(re.findall(r"!\[|<img ", body)),
    }


def main():
    os.chdir(git("rev-parse", "--show-toplevel").strip())
    listed = git("ls-files", "-co", "--exclude-standard", "*.md").splitlines()
    pages = sorted({p for p in listed if os.path.exists(p)})
    problems = []

    for page in pages:
        text = read(page)
        base, code = split(page)
        paired = not page.startswith(NO_PAIR)

        if paired:
            for other in LANGUAGES:
                path = version(base, other)
                if other == code:
                    continue
                if not os.path.exists(path):
                    if other in REQUIRED:
                        problems.append(f"{page}: missing {path}")
                elif f"]({os.path.basename(path)})" not in "\n".join(text.splitlines()[:20]):
                    problems.append(f"{page}: no link to {os.path.basename(path)} at the top")
            english = version(base, "")
            if code and os.path.exists(english):
                mine, reference = structure(text), structure(read(english))
                for part in mine:
                    if mine[part] != reference[part]:
                        problems.append(f"{page}: {part} differ from {english} ({mine[part]} / {reference[part]})")

        for url in links(text):
            if re.match(r"[a-zA-Z][a-zA-Z+.-]*:", url):
                continue
            path, _, anchor = url.partition("#")
            target = os.path.normpath(os.path.join(os.path.dirname(page), path)).replace("\\", "/") if path else page
            if not os.path.exists(target):
                problems.append(f"{page}: broken link {url}")
                continue
            if anchor and target.endswith(".md") and anchor not in anchors(target):
                problems.append(f"{page}: broken anchor {url}")
            if paired and target.endswith(".md"):
                target_base, target_code = split(target)
                if target_base == base or target_code == code:
                    continue
                better = version(target_base, code)
                if os.path.exists(better):
                    problems.append(f"{page}: {url} leads to the {LANGUAGES[target_code]} page, use {os.path.basename(better)}")
                elif target_code:
                    problems.append(f"{page}: {url} leads to the {LANGUAGES[target_code]} page, use the English one")

    print("\n".join(problems))
    print(f"{len(pages)} pages, {len(problems)} problem(s)")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
