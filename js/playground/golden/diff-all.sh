#!/bin/bash
# The golden harness of the playground, which compares the outputs of the facade on the JVM and in JS byte for byte.
# Each case calls the facade once, for a validation, a completion, tokens, a formatting, or a model or a plan of the
# visual editor. The harness also formats the output of each format case again in JS, and checks that it
# does not change. It runs the JS bundle that `:playground:compileProductionExecutableKotlinJs` builds, and does not
# build it.
#
# The arrays below list the cases. `all_cases` walks them twice, first to write the manifest of the cases, then to
# compare the outputs. Between the two walks, one batch of each runner writes the output of every case (see `runBatch`
# in `js/playground/src/jvmMain/kotlin/xdl/playground/Main.kt`).

set -u
cd "$(dirname "$0")/.."
pairs=(
  "gallery webapp"
  "gallery javalib"
  "gallery errors"
  "broken webapp"
  "refine refine-bad"
  "defaults defaults"
  "defaults defaults-conflict"
  "presets presets"
  "float float"
  "rule-body rule-body"
  "mapkeys mapkeys"
  "mapkeys mapkeys-bad"
  "qualified qualified"
  "qualified qualified-bad"
  "block-names block-names"
)
# Each entry is `<mode> <schema> [<config>] <needle>`. The cursor is after the needle (see `cursorAfter` in
# `Main.kt`).
#
# A needle in a `for` clause that names a target leaves the cursor in that name, which the completion reads as a
# partial name. `for\sJavaComponent\s&` is the only open `for` clause of the gallery, after an `&`. Its case then
# compares the whole pool of targets, which leaves out the type alias `DependencyNotation`
# (`docs/specs/extension-targets.md` §2.1).
#
# The `qualified-dot` and `qualified-deep` needles end in a dotted name or sit in one (see `QualifiedContinuation` in
# `:xdl-lsp-core`):
#
# - `x.`, a top-level head;
# - `x.w`, a rule head in the middle of its name, whose edit runs past the cursor to the end of `x.wid`;
# - `com.`, a package segment, and `com.example.`, the member under it;
# - `w.`, a dotted property name, which gets no item.
completions=(
  "complete-schema gallery with\sJa"
  "complete-schema gallery port:\sIn"
  "complete-schema gallery Symbol"
  "complete-schema gallery for\sJavaComponent\s&"
  "complete-schema broken x:\sIn"
  "complete-config gallery webapp webApp\s{"
  "complete-config gallery webapp hotReload\s{"
  "complete-config gallery javalib implementation\s["
  "complete-config sym sym mode\s"
  "complete-config sym sym track\s:release."
  'complete-config gallery empty \0'
  "complete-config defaults defaults defaults\s["
  "complete-config defaults defaults reloadDelayMs\s200\s}"
  "complete-config presets presets ]"
  "complete-config presets presets fast\s{"
  "complete-config presets presets presets\s["
  "complete-config float float f\s{"
  "complete-config union union proj\s{"
  "complete-config union union dep\s"
  "complete-config union union dep\s{\s"
  "complete-config union union ref\s"
  "complete-config union union extra\s"
  "complete-config qualified qualified-dot x."
  "complete-config qualified qualified-dot x.w"
  "complete-config qualified qualified-dot w."
  "complete-config qualified-deep qualified-deep com."
  "complete-config qualified-deep qualified-deep com.example."
)
# Each entry is `<mode> <file>`. The harness also formats the output of each case again (see `idem_case`).
formats=(
  "format-schema gallery"
  "format-schema defaults"
  "format-schema float"
  "format-config javalib"
  "format-config presets"
  "format-config float"
)
# Each entry is `<mode> <file>`.
tokenizations=(
  "tokenize-schema gallery"
  "tokenize-schema refine"
  "tokenize-schema closed"
  "tokenize-config javalib"
  "semantic-schema gallery"
  "semantic-schema refine"
  "semantic-schema closed"
  "semantic-config javalib"
  "semantic-config webapp"
)
# Each entry is `<schema> <config>`, for the model of the visual editor (`editorModel`). The schema `broken` does not
# build, and its answer is an `{error}`.
models=(
  "visual visual"
  "defaults defaults"
  "union union"
  "broken webapp"
)
# Each entry is `<schema> <config> <op>`, for the plan (`planEdit`) of the op in `golden/cases/<op>.op.json`. The op
# `set-version-bad` sets a value outside the range of its refinement, which the plan writes
# (`docs/specs/visual-editor-edits.md` §2). The file `bogus.op.json` holds no op, and its answer is an `{error}`.
plans=(
  "visual visual set-version"
  "visual visual reset-tags"
  "visual visual activate-fast"
  "visual visual switch-source"
  "visual visual override-name"
  "visual visual set-version-bad"
  "visual visual bogus"
)
manifest=golden/manifest.tsv
status=0
phase=emit

# A case that both platforms run. In the emit phase, it writes the manifest line of the case (see `runBatch` in
# `Main.kt`). In the compare phase, it compares the two outputs byte for byte.
run_case() {
  local name="$1"; shift
  if [ "$phase" = emit ]; then
    printf 'case\t%s' "$name"; printf '\t%s' "$@"; printf '\n'
    return
  fi
  local jvm_out="golden/out-$name.jvm.json" js_out="golden/out-$name.js.json"
  if [ ! -f "$jvm_out" ]; then
    # Deliberate: it shows the head of the file, and not its tail. The file is the stack trace of the case, which opens
    # with the exception and its top frames.
    echo "JVM RUN FAILED: $name"; head -3 "golden/jvm-err-$name.txt" 2>/dev/null; status=1; return
  fi
  if [ ! -f "$js_out" ]; then
    echo "JS RUN FAILED: $name"; status=1; return
  fi
  if cmp -s "$jvm_out" "$js_out"; then
    echo "IDENTICAL: $name"
  else
    echo "DIFFERS:   $name"
    diff "$jvm_out" "$js_out" | head -12
    status=1
  fi
}

# The second formatting of a format case, in JS only. Its input is the JS output of the case, so its manifest line
# follows the line of the case.
idem_case() {
  local name="$1" label="$2" mode="$3"
  if [ "$phase" = emit ]; then
    printf 'twice\t%s\t%s\t%s\n' "$name" "$mode" "golden/out-$name.js.json"
    return
  fi
  local once="golden/out-$name.js.json" twice="golden/out-$name.twice"
  if [ ! -f "$twice" ]; then
    echo "IDEMPOTENCE RUN FAILED: $label"; status=1; return
  fi
  if cmp -s "$once" "$twice"; then
    echo "IDEMPOTENT: $label"
  else
    echo "NOT IDEMPOTENT: $label"
    diff "$once" "$twice" | head -6
    status=1
  fi
}

# The extension of the case file that a single-file mode reads.
case_ext() {
  case "$1" in *-schema) echo xdls ;; *) echo xdl ;; esac
}

# Runs every case in the phase that `$phase` names.
all_cases() {
  local i=0 pair s c comp mode rest needle tok fmt f model plan op
  for pair in "${pairs[@]}"; do
    read -r s c <<<"$pair"
    run_case "$s-$c" "golden/cases/$s.xdls" "golden/cases/$c.xdl"
  done
  for comp in "${completions[@]}"; do
    read -r mode s rest <<<"$comp"
    i=$((i+1))
    if [ "$mode" = "complete-schema" ]; then
      run_case "comp$i-$mode-$s" "$mode" "golden/cases/$s.xdls" "$rest"
    else
      read -r c needle <<<"$rest"
      run_case "comp$i-$mode-$s-$c" "$mode" "golden/cases/$s.xdls" "golden/cases/$c.xdl" "$needle"
    fi
  done
  for model in "${models[@]}"; do
    read -r s c <<<"$model"
    run_case "editor-model-$s-$c" editor-model "golden/cases/$s.xdls" "golden/cases/$c.xdl"
  done
  for plan in "${plans[@]}"; do
    read -r s c op <<<"$plan"
    run_case "plan-edit-$s-$c-$op" plan-edit "golden/cases/$s.xdls" "golden/cases/$c.xdl" "golden/cases/$op.op.json"
  done
  for tok in "${tokenizations[@]}"; do
    read -r mode f <<<"$tok"
    run_case "$mode-$f" "$mode" "golden/cases/$f.$(case_ext "$mode")"
  done
  for fmt in "${formats[@]}"; do
    read -r mode f <<<"$fmt"
    run_case "$mode-$f" "$mode" "golden/cases/$f.$(case_ext "$mode")"
    idem_case "$mode-$f" "$mode $f" "$mode"
  done
}

# `golden/cases/gallery.xdls` is a copy of the skill example of `$gallery_source`, so that the harness runs the schema
# that the skill teaches. A difference of the two platforms on it is then a difference on the documented language.
#
# Deliberate: the harness keeps a copy, and does not read the example in place, since it reads every case by its name
# under `golden/cases/`. This check fails when the copy differs from the example.
gallery_source=../../agents/skills/xdl-lang/skills/xdl-authoring/reference/examples/traits-extensions.xdls
check_gallery() {
  if cmp -s golden/cases/gallery.xdls "$gallery_source"; then
    echo "IDENTICAL: golden/cases/gallery.xdls"
  else
    echo "GALLERY DRIFTED: golden/cases/gallery.xdls differs from $gallery_source"
    status=1
  fi
}

check_gallery

# The harness deletes every output first, since an output left by an earlier run would read as a passing case when a
# runner writes none. It reads a missing output as a failed case.
rm -f golden/out-* golden/jvm-err-*
phase=emit
all_cases > "$manifest"

# When a batch writes no output, such as after a build error or with no bundle, the harness stops with one line. It
# would otherwise print one failure per case. The output of the runner stays above that line.
batch_failed() { echo "$1 BATCH FAILED: no case output produced (see the output above)"; exit 1; }
../../gradlew jvmGolden --args "batch $manifest golden" -q --console=plain
produced=(golden/out-*.jvm.json); [ -e "${produced[0]}" ] || batch_failed JVM
node golden/run-js.mjs batch "$manifest" golden
produced=(golden/out-*.js.json); [ -e "${produced[0]}" ] || batch_failed JS

phase=compare
all_cases
exit $status
