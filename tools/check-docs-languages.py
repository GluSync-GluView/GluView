"""Checks that every documentation page exists in English (PAGE.md) and in Portuguese (PAGE.pt-BR.md).

For each pair: a link to the other language near the top, the same structure (headings, tables, lists, code
blocks and images) and links that stay in the page's language. For every page: relative links and anchors
that exist. It does not judge the translation itself.

Usage, from anywhere in the repository: python tools/check-docs-languages.py
"""
import os
import re
import subprocess
import sys

SUFFIX = ".pt-BR.md"
NO_PAIR = (".github/",)  # GitHub reads a single file here; the issue forms have one file per language


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, encoding="utf-8", check=True).stdout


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
        portuguese = page.endswith(SUFFIX)
        other = page[: -len(SUFFIX)] + ".md" if portuguese else page[: -len(".md")] + SUFFIX
        paired = not page.startswith(NO_PAIR)

        if paired and not os.path.exists(other):
            problems.append(f"{page}: missing {other}")
        elif paired:
            top = "\n".join(text.splitlines()[:20])
            if f"]({os.path.basename(other)})" not in top:
                problems.append(f"{page}: no link to {os.path.basename(other)} at the top")
            if not portuguese:
                mine, theirs = structure(text), structure(read(other))
                for part in mine:
                    if mine[part] != theirs[part]:
                        problems.append(f"{page}: {part} differ from {other} ({mine[part]} / {theirs[part]})")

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
            if paired and target != other and target.endswith(".md"):
                translated = target[: -len(".md")] + SUFFIX
                if portuguese and not target.endswith(SUFFIX) and os.path.exists(translated):
                    problems.append(f"{page}: {url} leads to the English page, use {os.path.basename(translated)}")
                if not portuguese and target.endswith(SUFFIX):
                    problems.append(f"{page}: {url} leads to the Portuguese page")

    print("\n".join(problems))
    print(f"{len(pages)} pages, {len(problems)} problem(s)")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
