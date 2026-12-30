#!/usr/bin/env bash
# Run the GPUI workbench in driver mode, on a private X display on Linux.
#
# Usage: GPUI_MATRIX_DIR=<private folder> scripts/emulator/gpui-display.sh <even-emu-gpui> [options]
# Leaves the display number and the PATH with its capture tools in that folder.
# Linux needs Xvfb, xdotool and ImageMagick import, or nix-shell to provide them.
set -euo pipefail
: "${GPUI_MATRIX_DIR:?set it to a private folder}"
if [[ $(uname -s) == Linux ]]; then
  if ! { command -v Xvfb && command -v xdotool && command -v import; } >/dev/null; then
    if [[ -n ${MATRIX_NIX_DISPLAY:-} ]] || ! command -v nix-shell >/dev/null; then
      echo "gpui-display: install Xvfb, xdotool and ImageMagick import" >&2
      exit 1
    fi
    printf -v launch '%q ' bash "$0" "$@"
    MATRIX_NIX_DISPLAY=1 exec nix-shell -p xorg-server xdotool imagemagick --run "exec $launch"
  fi
  # -terminate stops the server with its last client, so a crashed workbench leaves no display behind.
  Xvfb -terminate -displayfd 3 -screen 0 2560x1600x24 -nolisten tcp 3>"$GPUI_MATRIX_DIR/display" >&2 &
  for ((i = 0; i < 200; i++)); do
    [[ ! -s "$GPUI_MATRIX_DIR/display" ]] || break
    sleep 0.05
  done
  if ! read -r display <"$GPUI_MATRIX_DIR/display"; then
    echo "gpui-display: Xvfb did not start" >&2
    exit 1
  fi
  export DISPLAY=":$display"
  unset WAYLAND_DISPLAY WAYLAND_SOCKET
  printf '%s\n' "$PATH" >"$GPUI_MATRIX_DIR/path"
fi
export GPUI_KIT_DRIVER=stdin
exec bash "$(dirname "${BASH_SOURCE[0]}")/with-linux-deps.sh" "$@"
