#!/usr/bin/env bash
# ADR-107: starts the reference speech recognizer on the GitHub runner for the audio eval: whisper.cpp's
# whisper-server v1.9.2 (CPU build) serving ggml-small-q5_1, the multilingual model the
# English / Urdu / Urdu-English corpus is measured with. ADR-115: small, not large-v3-turbo — on the
# runner's 2 CPU threads large-v3-turbo could not encode one clip inside the app's 60 s read timeout
# (CI 40561240221 / 40683683022: 38/38 requests aborted, A2 = 0/19). Both artifacts are integrity-checked before
# use (the server tarball against the digest GitHub publishes for the release asset, the model against
# the sha256 recorded when it was first fetched). It answers the OpenAI-compatible path the app's
# LOCAL_SERVER binding calls. Nothing is started on a developer machine.
#
# Usage: whisper-server.sh <port>      (binds 127.0.0.1)
set -eu

PORT="${1:?port}"
WHISPER_TAG=v1.9.2
WHISPER_ASSET="whisper-bin-ubuntu-x64.tar.gz"
WHISPER_SHA256=46811a3ecf584307480a220b9ef5ff81b7b22dc41577cbc274ce3afc61f753b1
# ADR-115: small-q5_1 is the reference. ADR-138 (asr_scan) may name tiny or base instead, from this closed table only,
# each pinned to the sha256 Hugging Face's LFS pointer records (sizes 32,152,673 / 59,707,625 / 190,085,487; 2026-11-08).
case "${WHISPER_MODEL:-small-q5_1}" in
  tiny-q5_1)  MODEL_SHA256=818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7 ;;
  base-q5_1)  MODEL_SHA256=422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898 ;;
  small-q5_1) MODEL_SHA256=ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb ;;
  *) echo "::error::WHISPER_MODEL must be tiny-q5_1, base-q5_1 or small-q5_1"; exit 2 ;;
esac
MODEL_NAME="ggml-${WHISPER_MODEL:-small-q5_1}.bin"
DIR="$HOME/aaos-asr"
LOG="${WHISPER_LOG:-$PWD/ci-artifacts/whisper-server.log}"
mkdir -p "$DIR" "$(dirname "$LOG")"

if [ ! -x "$DIR/whisper-server" ]; then
  curl -fsSL --retry 4 -o "$DIR/$WHISPER_ASSET" \
    "https://github.com/ggml-org/whisper.cpp/releases/download/${WHISPER_TAG}/${WHISPER_ASSET}"
  echo "${WHISPER_SHA256}  $DIR/$WHISPER_ASSET" | sha256sum -c -
  tar -xzf "$DIR/$WHISPER_ASSET" -C "$DIR"
  BIN=$(find "$DIR" -type f -name whisper-server | head -1)
  [ -n "$BIN" ] || { echo "::error::whisper-server not found in $WHISPER_ASSET"; exit 1; }
  chmod +x "$BIN"
  ln -sf "$BIN" "$DIR/whisper-server"
fi
BIN_DIR=$(dirname "$(readlink -f "$DIR/whisper-server")")
export LD_LIBRARY_PATH="$BIN_DIR:${LD_LIBRARY_PATH:-}"

if [ ! -f "$DIR/$MODEL_NAME" ] || ! echo "${MODEL_SHA256}  $DIR/$MODEL_NAME" | sha256sum -c - > /dev/null 2>&1; then
  curl -fsSL --retry 4 -o "$DIR/$MODEL_NAME" \
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/${MODEL_NAME}"
  echo "${MODEL_SHA256}  $DIR/$MODEL_NAME" | sha256sum -c -
fi

# -l auto is only the default: every request names the driver's language ("en" / "ur").
nohup "$DIR/whisper-server" -m "$DIR/$MODEL_NAME" --host 127.0.0.1 --port "$PORT" \
  --inference-path /v1/audio/transcriptions -l auto -t "$(nproc)" > "$LOG" 2>&1 &
echo $! > "$DIR/whisper-server-$PORT.pid"

for _ in $(seq 1 60); do
  if curl -fsS "http://127.0.0.1:$PORT/" > /dev/null 2>&1; then
    echo "whisper-server ready on 127.0.0.1:$PORT ($WHISPER_TAG, $MODEL_NAME)"
    exit 0
  fi
  if ! kill -0 "$(cat "$DIR/whisper-server-$PORT.pid")" 2>/dev/null; then
    echo "::error::whisper-server exited during startup"; tail -40 "$LOG"; exit 1
  fi
  sleep 5
done
echo "::error::whisper-server did not answer in 300s"; tail -40 "$LOG"; exit 1
