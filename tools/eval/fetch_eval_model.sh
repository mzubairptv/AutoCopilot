#!/usr/bin/env bash
# Eval-model fetch: 16 parallel ranged curl downloads of the bound GGUF,
# assembled, sha256-verified against the HF LFS oid.
#
# ADR-030: the bound model is `gemma-2-2b-it` Q4_K_M (~1.59 GB), replacing
# `gemma-3n-E2B-it` Q4_K_M (~2.79 GB). Size and sha256 below are pinned to the
# canonical LFS object; a mismatch fails the run rather than yielding a bad model.
#
# Run from anywhere:  bash tools/eval/fetch_eval_model.sh
set -u

DEST="${DEST:-$HOME/aaos-eval}"
# ADR-130 D3: a benchmark candidate names all four, or none and the bound model is fetched. A candidate is pinned the
# same way, so naming only some would be a model with no integrity check.
if [ -n "${EVAL_MODEL_REPO:-}${EVAL_MODEL_FILE:-}${EVAL_MODEL_SIZE:-}${EVAL_MODEL_SHA:-}" ] \
  && { [ -z "${EVAL_MODEL_REPO:-}" ] || [ -z "${EVAL_MODEL_FILE:-}" ] || [ -z "${EVAL_MODEL_SIZE:-}" ] || [ -z "${EVAL_MODEL_SHA:-}" ]; }; then
  echo "EVAL_MODEL_REPO, EVAL_MODEL_FILE, EVAL_MODEL_SIZE and EVAL_MODEL_SHA must be set together"
  exit 1
fi
REPO="${EVAL_MODEL_REPO:-lmstudio-community/gemma-2-2b-it-GGUF}"
FILENAME="${EVAL_MODEL_FILE:-gemma-2-2b-it-Q4_K_M.gguf}"
URL="https://huggingface.co/${REPO}/resolve/main/${FILENAME}"
TOTAL="${EVAL_MODEL_SIZE:-1708582752}"
WANT_SHA="${EVAL_MODEL_SHA:-e0aee85060f168f0f2d8473d7ea41ce2f3230c1bc1374847505ea599288a7787}"
PARTS=16
# A private repository (the fine-tuned Granite) needs a read token. curl sends it only to huggingface.co: it drops the
# header on the redirect to the storage host, whose URL is already signed.
AUTH=()
if [ -n "${HF_TOKEN:-}" ]; then AUTH=(-H "Authorization: Bearer ${HF_TOKEN}"); fi

mkdir -p "$DEST"
cd "$DEST" || exit 1

FINAL="$DEST/$FILENAME"
if [ -f "$FINAL" ]; then
  SIZE=$(stat -c%s "$FINAL" 2>/dev/null || wc -c < "$FINAL")
  if [ "$SIZE" = "$TOTAL" ]; then
    echo "file already present and complete; verifying sha256..."
    GOT=$(sha256sum "$FINAL" | cut -d' ' -f1)
    if [ "$GOT" = "$WANT_SHA" ]; then
      echo "VERIFIED (cached): $FINAL"
      exit 0
    fi
    echo "sha256 mismatch on cached file — re-downloading"
    rm -f "$FINAL"
  fi
fi

STEP=$((TOTAL / PARTS))
PIDS=""
for i in $(seq 0 $((PARTS - 1))); do
  START=$((i * STEP))
  if [ "$i" -eq $((PARTS - 1)) ]; then END=$((TOTAL - 1)); else END=$(((i + 1) * STEP - 1)); fi
  PART="$DEST/$FILENAME.part$i"
  # resume: skip completed parts, truncate-continue partial ones
  if [ -f "$PART" ]; then
    PSIZE=$(stat -c%s "$PART" 2>/dev/null || wc -c < "$PART")
    EXPECT=$((END - START + 1))
    if [ "$PSIZE" -eq "$EXPECT" ]; then
      echo "part$i already complete"
      continue
    fi
  fi
  curl -sfL --retry 5 --retry-all-errors --speed-time 40 --speed-limit 10000 "${AUTH[@]}" \
    -r "$START-$END" -o "$PART" "$URL" &
  PIDS="$PIDS $!"
done

FAIL=0
for pid in $PIDS; do
  wait "$pid" || FAIL=1
done
if [ "$FAIL" -ne 0 ]; then
  echo "one or more parts failed — re-run to resume"
  exit 1
fi

# assemble
cat $(for i in $(seq 0 $((PARTS - 1))); do echo "$DEST/$FILENAME.part$i"; done) > "$FINAL"

GOT=$(sha256sum "$FINAL" | cut -d' ' -f1)
SIZE=$(stat -c%s "$FINAL" 2>/dev/null || wc -c < "$FINAL")
echo "assembled: $SIZE bytes (expected $TOTAL)"
if [ "$GOT" != "$WANT_SHA" ]; then
  echo "SHA256 MISMATCH: $GOT — do not use"
  exit 1
fi
rm -f "$DEST/$FILENAME".part*
echo "VERIFIED — $FINAL"
