#!/usr/bin/env bash
# Starts the reference SLM on the GitHub runner: llama.cpp's llama-server at the version pinned by
# the third_party/llama.cpp submodule (b11539, CPU build), serving the bound model gemma-2-2b-it
# Q4_K_M (ADR-030). Both artifacts are integrity-checked before use: the server tarball against the
# sha256 GitHub publishes for the release asset, the model by tools/eval/fetch_eval_model.sh against
# the canonical Hugging Face LFS oid. Nothing is started on a developer machine.
#
# Usage: llama-server.sh <port>      (binds 127.0.0.1; the emulator reaches it as 10.0.2.2:<port>)
set -eu

PORT="${1:?port}"
LLAMA_TAG=b11539
LLAMA_ASSET="llama-${LLAMA_TAG}-bin-ubuntu-x64.tar.gz"
LLAMA_SHA256=f2476a4337d2ab2efc4d845f40d362518b74442a4c9833a5e02d219f4c2086fb
MODEL_DIR="$HOME/aaos-eval"
# ADR-134: a candidate named by the same EVAL_MODEL_* variables the fetcher verifies; the bound model otherwise.
MODEL="$MODEL_DIR/${EVAL_MODEL_FILE:-gemma-2-2b-it-Q4_K_M.gguf}"
WORK="$HOME/llama"
LOG="${LLAMA_LOG:-$PWD/ci-artifacts/llama-server.log}"
mkdir -p "$WORK" "$(dirname "$LOG")"

if [ ! -x "$WORK/llama-server" ]; then
  curl -fsSL --retry 4 -o "$WORK/$LLAMA_ASSET" \
    "https://github.com/ggml-org/llama.cpp/releases/download/${LLAMA_TAG}/${LLAMA_ASSET}"
  echo "${LLAMA_SHA256}  $WORK/$LLAMA_ASSET" | sha256sum -c -
  tar -xzf "$WORK/$LLAMA_ASSET" -C "$WORK"
  BIN=$(find "$WORK" -type f -name llama-server | head -1)
  [ -n "$BIN" ] || { echo "::error::llama-server not found in $LLAMA_ASSET"; exit 1; }
  ln -sf "$BIN" "$WORK/llama-server"
fi
BIN_DIR=$(dirname "$(readlink -f "$WORK/llama-server")")
export LD_LIBRARY_PATH="$BIN_DIR:${LD_LIBRARY_PATH:-}"

DEST="$MODEL_DIR" bash tools/eval/fetch_eval_model.sh

# Memory (CI 41183407302): with the defaults this server started at 5.0 GB and grew to 6.2 GB during the
# spoken-corpus eval until the 7.9 GB runner had 66 MB left and was shut down (twice before, with no
# output). The evals send one request at a time, so ONE slot is enough, and the in-RAM prompt cache is
# turned off. Neither changes what greedy decoding produces. Each flag is passed only if this build
# knows it, so an older binary still starts.
MEM_FLAGS=""
HELP=$("$WORK/llama-server" --help 2>&1 || true)
case "$HELP" in *"--parallel"*) MEM_FLAGS="$MEM_FLAGS --parallel 1" ;; esac
case "$HELP" in *"--cache-ram"*) MEM_FLAGS="$MEM_FLAGS --cache-ram 0" ;; esac
echo "llama-server memory flags:${MEM_FLAGS:- (none supported)}"

# ADR-134: one closed extra flag. --no-jinja makes the server render with llama.cpp's built-in template, which is what the
# in-app engine uses, so the two renderings can be compared on one model (ADR-130's control gap). Nothing else is accepted.
case "${LLAMA_SERVER_TEMPLATE:-jinja}" in
  jinja) ;;
  builtin) MEM_FLAGS="$MEM_FLAGS --no-jinja"; echo "chat template: llama.cpp built-in (--no-jinja)" ;;
  *) echo "::error::LLAMA_SERVER_TEMPLATE must be jinja or builtin"; exit 2 ;;
esac

# shellcheck disable=SC2086
# Without --ctx-size the server takes the context the model declares. Granite 4.0 H 1B declares enough for n_ctx_slot = 748544
# (run 42169689523), which left an emulator job 681 MB and lost the runner (run 42639982330). Only a number is accepted; unset keeps the
# server's own default, so every other job is unchanged.
CTX_FLAGS=""
case "${LLAMA_SERVER_CTX:-}" in
  "") ;;
  *[!0-9]*) echo "::error::LLAMA_SERVER_CTX must be a number"; exit 1 ;;
  *) CTX_FLAGS="--ctx-size $LLAMA_SERVER_CTX" ;;
esac

nohup "$WORK/llama-server" \
  -m "$MODEL" --host 127.0.0.1 --port "$PORT" $MEM_FLAGS $CTX_FLAGS > "$LOG" 2>&1 &
echo $! > "$WORK/llama-server-$PORT.pid"

for _ in $(seq 1 120); do
  if curl -fsS "http://127.0.0.1:$PORT/health" > /dev/null 2>&1; then
    echo "llama-server ready on 127.0.0.1:$PORT ($("$WORK/llama-server" --version 2>&1 | head -2 | tr '\n' ' '))"
    exit 0
  fi
  if ! kill -0 "$(cat "$WORK/llama-server-$PORT.pid")" 2>/dev/null; then
    echo "::error::llama-server exited during startup"; tail -40 "$LOG"; exit 1
  fi
  sleep 5
done
echo "::error::llama-server did not become healthy in 600s"; tail -40 "$LOG"; exit 1
