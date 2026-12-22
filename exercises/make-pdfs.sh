#!/usr/bin/env bash
# Renders every sheet in exercises/ and projects/ to PDF, or only the one whose markdown
# file is given:  exercises/make-pdfs.sh exercises/Exercise4.md
# Markdown to HTML via marked, HTML to PDF via headless Chrome.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ $# -gt 0 ]; then
  MDS=("$(realpath "$1")")
else
  MDS=("$HERE"/*.md "$HERE"/../projects/*.md)
fi

# pdf-lib stamps the page numbers; cached outside the repo so nothing is vendored in.
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/datasys-pdf"
[ -d "$CACHE/node_modules/pdf-lib" ] || npm install --prefix "$CACHE" pdf-lib >/dev/null 2>&1

# A desktop Chrome that is already running takes over any plain call ("Opening in existing
# browser session") and never returns, so every call here gets a throwaway profile of its own.
PROFILE="$(mktemp -d)"
trap 'rm -rf "$PROFILE"' EXIT

# The sheets are set in Segoe UI and Consolas. On WSL those fonts live on the Windows side,
# where a Linux Chrome only finds them through fontconfig, so hand it a config that looks there.
if [ -d /mnt/c/Windows/Fonts ]; then
  cat > "$PROFILE/fonts.conf" <<'EOF'
<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "fonts.dtd">
<fontconfig>
  <include ignore_missing="yes">/etc/fonts/fonts.conf</include>
  <dir>/mnt/c/Windows/Fonts</dir>
</fontconfig>
EOF
  export FONTCONFIG_FILE="$PROFILE/fonts.conf"
fi

# Windows Chrome cannot read Linux paths, so hand it Windows ones.
winpath() { case "$1" in *.exe) wslpath -w "$2";; *) echo "$2";; esac; }
winurl()  { case "$1" in *.exe) echo "file:///$(wslpath -w "$2" | tr '\\' '/')";; *) echo "file://$2";; esac; }

# Linux Chrome comes first: Windows Chrome cannot lock a profile on the WSL filesystem and
# hangs instead of failing, so every probe gets a timeout and a hanging candidate is skipped.
# Playwright's headless shell (npx playwright install chromium) renders PDFs without the
# browser services that make the full Chromium hang in a sandbox.
CHROME=""
for candidate in \
  "$(command -v google-chrome || true)" \
  "$(command -v chromium || true)" \
  "$(ls -d "$HOME"/.cache/ms-playwright/chromium_headless_shell-*/chrome-headless-shell-linux64/chrome-headless-shell 2>/dev/null | tail -1)" \
  "/mnt/c/Program Files/Google/Chrome/Application/chrome.exe" \
  "/mnt/c/Program Files (x86)/Google/Chrome/Application/chrome.exe"; do
  # -x is not proof it runs: a Windows .exe on /mnt/c looks executable but fails
  # with "Exec format error" when WSL interop is not registered.
  if [ -n "$candidate" ] && [ -x "$candidate" ] \
     && timeout 30 "$candidate" --headless --no-sandbox --user-data-dir="$(winpath "$candidate" "$PROFILE")" --version >/dev/null 2>&1; then
    CHROME="$candidate"; break
  fi
done
[ -n "$CHROME" ] || { echo "No Chrome found" >&2; exit 1; }

PDFS=()
for md in "${MDS[@]}"; do
  DIR="$(dirname "$md")"
  name="$(basename "$md" .md)"
  html="$DIR/.$name.html"
  {
    cat "$HERE/pdf-style.html"
    npx --yes marked -i "$md" 2>/dev/null
    echo "</body></html>"
  } > "$html"

  timeout 120 "$CHROME" --headless --no-sandbox --disable-gpu --no-pdf-header-footer \
    --user-data-dir="$(winpath "$CHROME" "$PROFILE")" \
    --print-to-pdf="$(winpath "$CHROME" "$DIR/$name.pdf")" "$(winurl "$CHROME" "$html")" 2>/dev/null
  rm -f "$html"
  PDFS+=("$DIR/$name.pdf")
  echo "$name.pdf"
done

NODE_PATH="$CACHE/node_modules" node "$HERE/add-page-numbers.cjs" "${PDFS[@]}"
echo "page numbers stamped"
