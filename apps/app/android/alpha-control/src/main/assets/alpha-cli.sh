#!/bin/sh
set -eu

usage() {
  printf '%s\n' "Usage: alpha <version|battery|notify <title> <body>|share <text>|screen>" >&2
}

json_escape() {
  printf '%sx' "$1" | LC_ALL=C awk '
    BEGIN {
      for (i = 1; i < 128; i++) ord[sprintf("%c", i)] = i
      data = ""
      first = 1
    }
    {
      if (!first) data = data "\n"
      first = 0
      data = data $0
    }
    END {
      data = substr(data, 1, length(data) - 1)
      out = ""
      n = length(data)
      for (i = 1; i <= n; i++) {
        ch = substr(data, i, 1)
        if (ch == "\\") out = out "\\\\"
        else if (ch == "\"") out = out "\\\""
        else if (ch == "\b") out = out "\\b"
        else if (ch == "\f") out = out "\\f"
        else if (ch == "\n") out = out "\\n"
        else if (ch == "\r") out = out "\\r"
        else if (ch == "\t") out = out "\\t"
        else if ((ch in ord) && ord[ch] < 32) out = out sprintf("\\u%04x", ord[ch])
        else out = out ch
      }
      printf "%s", out
    }
  '
}

load_bridge_config() {
  cfg="${ALPHA_BRIDGE_CONFIG:-${XDG_CONFIG_HOME:-$HOME/.config}/alpha/bridge.env}"
  if [ -n "${ALPHA_BRIDGE_URL:-}" ] && [ -n "${ALPHA_BRIDGE_TOKEN:-}" ]; then
    return 0
  fi
  if [ ! -f "$cfg" ]; then
    printf '%s\n' '{"ok":false,"code":"BRIDGE_UNCONFIGURED","error":"Bridge config not found"}' >&2
    return 4
  fi
  if [ -L "$cfg" ]; then
    printf '%s\n' '{"ok":false,"code":"UNSAFE_CONFIG","error":"Bridge config must not be a symlink"}' >&2
    return 4
  fi
  perms="$(ls -ld "$cfg" 2>/dev/null | awk '{print $1}')"
  case "$perms" in
    -rw-------*|-r--------*)
      ;;
    *)
      printf '%s\n' '{"ok":false,"code":"UNSAFE_CONFIG_PERMISSIONS","error":"Bridge config must have 0600 or 0400 permissions"}' >&2
      return 4
      ;;
  esac
  file_url=""
  file_token=""
  while IFS= read -r raw_line || [ -n "$raw_line" ]; do
    line="$(printf '%s' "$raw_line" | tr -d '\r')"
    case "$line" in
      ''|'#'*)
        continue
        ;;
      ALPHA_BRIDGE_URL=*)
        file_url="${line#ALPHA_BRIDGE_URL=}"
        ;;
      ALPHA_BRIDGE_TOKEN=*)
        file_token="${line#ALPHA_BRIDGE_TOKEN=}"
        ;;
    esac
  done < "$cfg"
  strip_quotes() {
    val="$1"
    case "$val" in
      \"*\")
        val="${val#\"}"
        val="${val%\"}"
        ;;
      \'*\')
        val="${val#\'}"
        val="${val%\'}"
        ;;
    esac
    printf '%s' "$val"
  }
  if [ -z "${ALPHA_BRIDGE_URL:-}" ] && [ -n "$file_url" ]; then
    ALPHA_BRIDGE_URL="$(strip_quotes "$file_url")"
  fi
  if [ -z "${ALPHA_BRIDGE_TOKEN:-}" ] && [ -n "$file_token" ]; then
    ALPHA_BRIDGE_TOKEN="$(strip_quotes "$file_token")"
  fi
  if [ -z "${ALPHA_BRIDGE_URL:-}" ] || [ -z "${ALPHA_BRIDGE_TOKEN:-}" ]; then
    printf '%s\n' '{"ok":false,"code":"BRIDGE_UNCONFIGURED","error":"ALPHA_BRIDGE_URL and ALPHA_BRIDGE_TOKEN are required"}' >&2
    return 4
  fi
  return 0
}

validate_loopback_url() {
  base="${1%/}"
  case "$base" in
    http://127.0.0.1:*|http://localhost:*)
      port_part="${base#http://127.0.0.1:}"
      if [ "$port_part" = "$base" ]; then
        port_part="${base#http://localhost:}"
      fi
      case "$port_part" in
        ''|*[!0-9]*)
          printf '%s\n' '{"ok":false,"code":"INVALID_BRIDGE_URL","error":"Bridge URL must target loopback host and numeric port"}' >&2
          return 4
          ;;
      esac
      printf '%s' "$base"
      return 0
      ;;
    *)
      printf '%s\n' '{"ok":false,"code":"INVALID_BRIDGE_URL","error":"Bridge URL must use http://127.0.0.1:<port> or http://localhost:<port>"}' >&2
      return 4
      ;;
  esac
}

request_bridge() {
  method="$1"
  path="$2"
  body="${3:-}"

  load_bridge_config || return $?
  base_url="$(validate_loopback_url "$ALPHA_BRIDGE_URL")" || return $?
  case "$ALPHA_BRIDGE_TOKEN" in
    ''|*[!abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-]*)
      printf '%s\n' '{"ok":false,"code":"INVALID_TOKEN","error":"Bridge token contains unsupported characters"}' >&2
      return 4
      ;;
  esac

  curl_bin="${ALPHA_CURL_BIN:-curl}"
  tmp_body="$(mktemp "${TMPDIR:-/tmp}/alpha-cli.XXXXXX")"
  trap 'rm -f "$tmp_body"' EXIT HUP INT TERM

  set +e
  if [ "$method" = "POST" ]; then
    http_code="$(printf 'header = "Authorization: Bearer %s"\nheader = "Content-Type: application/json"\n' "$ALPHA_BRIDGE_TOKEN" | \
      "$curl_bin" -sS --connect-timeout 3 --max-time 10 -K - -X POST \
        --data-binary "$body" -o "$tmp_body" -w '%{http_code}' "${base_url}${path}" 2>/dev/null)"
    curl_rc=$?
  else
    http_code="$(printf 'header = "Authorization: Bearer %s"\n' "$ALPHA_BRIDGE_TOKEN" | \
      "$curl_bin" -sS --connect-timeout 3 --max-time 10 -K - -X GET \
        -o "$tmp_body" -w '%{http_code}' "${base_url}${path}" 2>/dev/null)"
    curl_rc=$?
  fi
  set -e

  if [ "$curl_rc" -ne 0 ]; then
    rm -f "$tmp_body"
    trap - EXIT HUP INT TERM
    printf '%s\n' '{"ok":false,"code":"BRIDGE_UNREACHABLE","error":"Alpha Linux bridge is disabled or unreachable"}' >&2
    return 4
  fi

  resp="$(cat "$tmp_body")"
  rm -f "$tmp_body"
  trap - EXIT HUP INT TERM

  case "$http_code" in
    200|201)
      if [ -z "$resp" ]; then
        return 1
      fi
      printf '%s\n' "$resp"
      case "$resp" in
        *'"available":false'*)
          return 1
          ;;
      esac
      return 0
      ;;
    204|404)
      if [ -n "$resp" ]; then
        printf '%s\n' "$resp" >&2
      fi
      return 1
      ;;
    400|413|422)
      if [ -n "$resp" ]; then
        printf '%s\n' "$resp" >&2
      fi
      return 2
      ;;
    403)
      if [ -n "$resp" ]; then
        printf '%s\n' "$resp" >&2
      fi
      return 3
      ;;
    *)
      if [ -n "$resp" ]; then
        printf '%s\n' "$resp" >&2
      fi
      return 4
      ;;
  esac
}

if [ "$#" -lt 1 ]; then
  usage
  exit 2
fi

cmd="$1"
shift

case "$cmd" in
  -h|--help)
    usage
    exit 0
    ;;
  version)
    if [ "$#" -ne 0 ]; then
      usage
      exit 2
    fi
    request_bridge GET /v1/version
    ;;
  battery)
    if [ "$#" -ne 0 ]; then
      usage
      exit 2
    fi
    request_bridge GET /v1/battery
    ;;
  notify)
    if [ "$#" -ne 2 ] || [ -z "$1" ] || [ -z "$2" ]; then
      usage
      exit 2
    fi
    title_esc="$(json_escape "$1")"
    body_esc="$(json_escape "$2")"
    request_bridge POST /v1/notify "$(printf '{"title":"%s","body":"%s"}' "$title_esc" "$body_esc")"
    ;;
  share)
    if [ "$#" -ne 1 ] || [ -z "$1" ]; then
      usage
      exit 2
    fi
    text_esc="$(json_escape "$1")"
    request_bridge POST /v1/share "$(printf '{"text":"%s"}' "$text_esc")"
    ;;
  screen)
    if [ "$#" -ne 0 ]; then
      usage
      exit 2
    fi
    request_bridge GET /v1/screen
    ;;
  *)
    usage
    exit 2
    ;;
esac
