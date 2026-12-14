name: Peta repo

on:
  push:
    paths: ["**.kt", "**.kts", "**.toml", "**.gradle", "**/AndroidManifest.xml", ".github/workflows/repo-map.yml"]
  workflow_dispatch:

permissions:
  contents: write

concurrency:
  group: repo-map-${{ github.ref }}
  cancel-in-progress: true

jobs:
  map:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7

      - name: Buat REPO_MAP.md
        shell: python
        run: |
          import re, subprocess

          # Komentar dan isi string dibuang supaya tidak terbaca sebagai kode
          LIT = re.compile(r'`[^`\n]*`|//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])+\'', re.S)
          TOK = re.compile(r"::\s*class\b|\b(?:fun\s+interface|class|interface|object|fun|val|var|typealias)\b|[(){}]")

          def blank(m):
              s = m.group()
              if s[0] == "`":
                  return s
              return ('""' if s[0] in "\"'" else " ") + "\n" * s.count("\n")

          def signature(code, i):
              start = max(code.rfind(c, 0, i) for c in "\n{};") + 1
              end, depth = i, 0
              while end < len(code):
                  c = code[end]
                  depth += (c in "([") - (c in ")]")
                  if depth <= 0 and c in "{}=":
                      break
                  if depth <= 0 and c == "\n":
                      if not code[:end].rstrip().endswith((":", ",")) and code[end:].lstrip()[:1] not in (":", "{", "=", ","):
                          break
                  end += 1
              sig = " ".join(code[start:end].split())
              if re.search(r"@Composable\s*(?:@\w+(?:\([^()]*\))?\s*)*$", code[:start]):
                  sig = "@Composable " + sig
              return sig[:150] + ("…" if len(sig) > 150 else "")

          def declarations(code):
              stack, parens, pending = [], 0, False  # stack: True = isi class/object
              for m in TOK.finditer(code):
                  t, i = m.group(), m.start()
                  if t == "(":
                      parens += 1
                  elif t == ")":
                      parens -= 1
                  elif t == "{":
                      stack.append(pending and not parens)
                      pending = pending and parens > 0
                  elif t == "}":
                      if stack:
                          stack.pop()
                      pending = pending and parens > 0
                  elif t[0] != ":" and not parens:
                      pending = False
                      anonymous = (t == "object" and code[m.end():].lstrip()[:1] in ("{", ":")
                                   and not code[:i].rstrip().endswith("companion"))
                      if anonymous or t in ("val", "var"):
                          continue
                      if all(stack):  # lewati fungsi lokal di dalam fungsi
                          yield code.count("\n", 0, i) + 1, len(stack), signature(code, i)
                      pending = t not in ("fun", "typealias")

          files = subprocess.check_output(["git", "ls-files", "-z"], text=True).split("\0")
          out = ["# Peta repo (otomatis, jangan diedit)", "Format: L<baris> deklarasi."]
          for path in files:
              if path.endswith(".kt"):
                  src = open(path, encoding="utf-8").read()
                  out += ["", f"## {path} ({len(src.splitlines())} baris)"]
                  out += [f"{'  ' * d}- L{n} {s}" for n, d, s in declarations(LIT.sub(blank, src))]
          out += ["", "## Konfigurasi"]
          out += [f"- {p}" for p in files if p.endswith((".gradle", ".gradle.kts", ".toml", "AndroidManifest.xml"))]
          open("REPO_MAP.md", "w", encoding="utf-8").write("\n".join(out) + "\n")

      - name: Commit kalau berubah
        run: |
          git add REPO_MAP.md
          git diff --cached --quiet && exit 0
          git config user.name "github-actions[bot]"
          git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
          git commit -m "chore: perbarui REPO_MAP.md"
          git pull --rebase
          git push