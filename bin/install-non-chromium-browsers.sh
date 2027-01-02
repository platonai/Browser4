#!/usr/bin/env bash
# =============================================================================
# 非 Chromium 浏览器一键安装脚本（Linux / macOS）
#
# 目标：安装 Lightpanda / Moli / Obscura / Blood 四款非 Chromium 内核浏览器，
#       供 Browser4 的 NonChromiumBrowserSmokeTest 和日常使用。
#
# 支持平台：Linux (x86_64 / aarch64)、macOS (x86_64 / arm64；Blood 仅 arm64)
# 依赖：curl, tar/unzip/gzip, bash >= 3.2
#
# 用法：
#   ./install-non-chromium-browsers.sh                          # 装全部四款
#   ./install-non-chromium-browsers.sh --only Lightpanda        # 只装 Lightpanda
#   ./install-non-chromium-browsers.sh --only Moli,Obscura,Blood
#   ./install-non-chromium-browsers.sh --dry-run                # 只打印要做什么
#   ./install-non-chromium-browsers.sh --verify-only            # 只检查版本，不装
#   ./install-non-chromium-browsers.sh --force                  # 强制重装
# =============================================================================

set -euo pipefail

# ---------------------------------------------------------------------------
# 参数解析
# ---------------------------------------------------------------------------
ONLY="Lightpanda,Moli,Obscura,Blood"
DRY_RUN=false
VERIFY_ONLY=false
FORCE=false

while [[ $# -gt 0 ]]; do
    case "$1" in
        --only)       ONLY="$2"; shift 2 ;;
        --dry-run)    DRY_RUN=true; shift ;;
        --verify-only) VERIFY_ONLY=true; shift ;;
        --force)      FORCE=true; shift ;;
        *) echo "Unknown arg: $1"; exit 1 ;;
    esac
done

IFS=',' read -ra TARGETS <<< "$ONLY"

# ---------------------------------------------------------------------------
# 工具函数
# ---------------------------------------------------------------------------
STEP='\033[36m'   # cyan
OK='\033[32m'     # green
SKIP='\033[33m'   # yellow
WARN='\033[33m'
ERR='\033[31m'    # red
MAGENTA='\033[35m'
BOLD='\033[1m'
NC='\033[0m'

step() { echo -e "  → ${STEP}$*${NC}"; }
ok()   { echo -e "    ✅ ${OK}$*${NC}"; }
skip() { echo -e "    ⏭️  ${SKIP}$*${NC}"; }
warn() { echo -e "    ⚠️  ${WARN}$*${NC}"; }
err()  { echo -e "    ❌ ${ERR}$*${NC}"; }

PLATFORM="unknown"
ARCH="$(uname -m)"
case "$(uname -s)" in
    Darwin) PLATFORM="macos" ;;
    Linux)  PLATFORM="linux" ;;
    *)      echo "Unsupported OS: $(uname -s)"; exit 1 ;;
esac
[[ "$ARCH" == "arm64" || "$ARCH" == "aarch64" ]] && ARCH_TAG="aarch64" || ARCH_TAG="x86_64"

INSTALL_BIN_DIR="${HOME}/.local/bin"

cmd_exists() { command -v "$1" &>/dev/null; }

ensure_bin_dir() {
    if [[ "$DRY_RUN" == "true" ]]; then step "Would create $INSTALL_BIN_DIR + ensure in PATH"; return; fi
    mkdir -p "$INSTALL_BIN_DIR"
    # 确保 PATH 包含 ~/.local/bin
    case ":$PATH:" in
        *":$INSTALL_BIN_DIR:"*) ;;
        *) echo "export PATH=\"$INSTALL_BIN_DIR:\$PATH\"" >> "${HOME}/.bashrc" 2>/dev/null || true
           echo "export PATH=\"$INSTALL_BIN_DIR:\$PATH\"" >> "${HOME}/.zshrc"  2>/dev/null || true
           export PATH="$INSTALL_BIN_DIR:$PATH" ;;
    esac
}

# ---------------------------------------------------------------------------
# Lightpanda 安装
#   macOS:   brew install lightpanda-io/browser/lightpanda
#   Linux:   GitHub release 下载
# ---------------------------------------------------------------------------
install_lightpanda() {
    echo -e "\n${MAGENTA}== Lightpanda ==${NC}"
    local binary="lightpanda" target="$INSTALL_BIN_DIR/lightpanda"

    if cmd_exists "$binary"; then
        skip "already installed ($($binary --version 2>&1 | head -1))"
        return 0
    fi
    if [[ "$FORCE" == "true" && -f "$target" ]]; then
        step "Removing existing $binary (Force)"
        rm -f "$target"
    fi

    if [[ "$PLATFORM" == "macos" ]] && cmd_exists brew; then
        step "Installing via Homebrew"
        if [[ "$DRY_RUN" == "true" ]]; then echo "    brew install lightpanda-io/browser/lightpanda"; return 0; fi
        brew install lightpanda-io/browser/lightpanda
    elif [[ "$PLATFORM" == "linux" || "$PLATFORM" == "macos" ]]; then
        ensure_bin_dir
        if [[ "$DRY_RUN" == "true" ]]; then step "Would download from GitHub release"; return 0; fi

        local os_tag="$PLATFORM"
        # Lightpanda artifact naming 尝试 8 种 pattern
        local patterns=(
            "lightpanda-$ARCH_TAG-$os_tag.tar.gz"
            "lightpanda-$ARCH_TAG-$os_tag.zip"
            "lightpanda-$os_tag-$ARCH_TAG.tar.gz"
            "lightpanda-$ARCH_TAG-pc-linux-gnu.tar.gz"
            "lightpanda-$ARCH_TAG-apple-darwin.tar.gz"
            "lightpanda-$ARCH_TAG-unknown-linux-gnu.tar.gz"
            "lightpanda-$ARCH_TAG-unknown-linux-musl.tar.gz"
        )

        local tmpdir="$(mktemp -d)"
        local downloaded=""
        for p in "${patterns[@]}"; do
            local url="https://github.com/lightpanda-io/browser/releases/latest/download/$p"
            step "Trying $p"
            if curl -fsSL -o "$tmpdir/$p" "$url" 2>/dev/null; then
                downloaded="$p"; break
            fi
        done

        if [[ -z "$downloaded" ]]; then
            # Fallback: GitHub API 查 asset
            step "Trying GitHub API fallback..."
            local assets
            assets="$(curl -fsSL https://api.github.com/repos/lightpanda-io/browser/releases/latest \
                | jq -r ".assets[].name" 2>/dev/null || true)"
            if [[ -n "$assets" ]]; then
                downloaded="$(echo "$assets" | grep -iE "lightpanda.*$ARCH_TAG|lightpanda.*$os_tag" | head -1)"
                if [[ -n "$downloaded" ]]; then
                    curl -fsSL -o "$tmpdir/$downloaded" \
                        "https://github.com/lightpanda-io/browser/releases/latest/download/$downloaded"
                fi
            fi
        fi

        if [[ -z "$downloaded" ]]; then
            err "Could not download Lightpanda. Check https://github.com/lightpanda-io/browser/releases"
            rm -rf "$tmpdir"; return 1
        fi

        # 解压
        if [[ "$downloaded" == *.tar.gz || "$downloaded" == *.tgz ]]; then
            tar -xzf "$tmpdir/$downloaded" -C "$tmpdir"
        elif [[ "$downloaded" == *.zip ]]; then
            unzip -oq "$tmpdir/$downloaded" -d "$tmpdir"
        fi

        local found
        found="$(find "$tmpdir" -name "lightpanda" -type f 2>/dev/null | head -1)"
        if [[ -n "$found" ]]; then
            cp "$found" "$target"
            chmod +x "$target"
        else
            err "Binary 'lightpanda' not found in archive"
            rm -rf "$tmpdir"; return 1
        fi
        rm -rf "$tmpdir"
    else
        err "Unsupported platform: $PLATFORM"
        return 1
    fi

    if [[ -x "$target" ]]; then
        ok "installed at $target ($($binary --version 2>&1 | head -1))"
        return 0
    else
        err "install failed"
        return 1
    fi
}

# ---------------------------------------------------------------------------
# Moli 安装（Lexmount 出品）——官方 install script
# ---------------------------------------------------------------------------
install_moli() {
    echo -e "\n${MAGENTA}== Moli (Lexmount) ==${NC}"
    local binary="moli"

    if cmd_exists "$binary"; then
        skip "already installed ($($binary --version 2>&1 | head -1))"
        return 0
    fi

    local installer_url="https://github.com/lexmount/moli/releases/latest/download/moli-installer.sh"
    step "Running official installer: $installer_url"
    if [[ "$DRY_RUN" == "true" ]]; then
        echo "    curl -fsSL $installer_url | sh"; return 0
    fi
    curl -fsSL "$installer_url" | bash || {
        warn "installer returned non-zero, checking if binary exists..."
    }

    if cmd_exists "$binary"; then
        ok "installed ($($binary --version 2>&1 | head -1))"
        return 0
    else
        warn "installer ran but binary not on PATH — may need shell restart"
        return 0
    fi
}

# ---------------------------------------------------------------------------
# Obscura 安装（h4ckf0r0day 出品）——直接下 GitHub release
# ---------------------------------------------------------------------------
install_obscura() {
    echo -e "\n${MAGENTA}== Obscura (h4ckf0r0day) ==${NC}"
    local binary="obscura" target="$INSTALL_BIN_DIR/obscura"

    if cmd_exists "$binary" && [[ -x "$target" ]]; then
        skip "already installed at $target ($($binary --version 2>&1 | head -1))"
        return 0
    fi
    if [[ "$FORCE" == "true" && -f "$target" ]]; then
        step "Removing existing $binary (Force)"
        rm -f "$target"
    fi

    ensure_bin_dir
    if [[ "$DRY_RUN" == "true" ]]; then step "Would download from GitHub release"; return 0; fi

    local arch="$ARCH_TAG"
    local os_tag="$PLATFORM"
    local tmpdir="$(mktemp -d)"

    # Obscura 四种变体: render-stealth → render → plain-stealth → plain
    local variants=("render-stealth" "render" "plain-stealth" "plain")
    local downloaded=""

    step "Looking up latest release assets..."
    local assets
    assets="$(curl -fsSL https://api.github.com/repos/h4ckf0r0day/obscura/releases/latest \
        | jq -r '.assets[].name' 2>/dev/null || true)"

    if [[ -z "$assets" ]]; then
        warn "GitHub API failed, trying direct patterns..."
        for variant in "${variants[@]}"; do
            local name="obscura-$arch-$os_tag-$variant.tar.gz"
            if curl -fsSL -o "$tmpdir/$name" "https://github.com/h4ckf0r0day/obscura/releases/latest/download/$name" 2>/dev/null; then
                downloaded="$name"; break
            fi
        done
    else
        for variant in "${variants[@]}"; do
            downloaded="$(echo "$assets" | grep "obscura-$arch-$os_tag-$variant" | head -1)"
            if [[ -n "$downloaded" ]]; then
                step "Selected variant: $downloaded"
                curl -fsSL -o "$tmpdir/$downloaded" \
                    "https://github.com/h4ckf0r0day/obscura/releases/latest/download/$downloaded" || continue
                break
            fi
        done
    fi

    if [[ -z "$downloaded" || ! -f "$tmpdir/$downloaded" ]]; then
        err "Could not download Obscura. Check https://github.com/h4ckf0r0day/obscura/releases"
        rm -rf "$tmpdir"; return 1
    fi

    # 解压
    step "Extracting $downloaded"
    if [[ "$downloaded" == *.tar.gz ]]; then
        tar -xzf "$tmpdir/$downloaded" -C "$tmpdir"
    fi

    local found
    found="$(find "$tmpdir" -name "obscura" -type f 2>/dev/null | head -1)"
    if [[ -n "$found" ]]; then
        cp "$found" "$target"
        chmod +x "$target"
    else
        err "Binary 'obscura' not found in archive contents"
        rm -rf "$tmpdir"; return 1
    fi
    rm -rf "$tmpdir"

    ok "installed at $target ($($binary --version 2>&1 | head -1))"
    return 0
}

# ---------------------------------------------------------------------------
# Blood 安装（context-dot-dev 出品）—— 直接下 GitHub release 单文件 gzip
#   Linux: x64 / arm64；macOS: arm64
# ---------------------------------------------------------------------------
install_blood() {
    echo -e "\n${MAGENTA}== Blood Browser ==${NC}"
    local binary="blood-browser" target="$INSTALL_BIN_DIR/blood-browser"
    local blood_only=false
    if [[ ${#TARGETS[@]} -eq 1 && ( "${TARGETS[0]}" == "Blood" || "${TARGETS[0]}" == "blood" ) ]]; then
        blood_only=true
    fi

    if [[ "$FORCE" != "true" ]] && cmd_exists "$binary"; then
        local resolved version
        resolved="$(command -v "$binary")"
        if ! version="$("$resolved" --version 2>&1)"; then
            err "$binary at $resolved failed to run: $(printf '%s' "$version" | head -1)"
            return 1
        fi
        version="${version%%$'\n'*}"
        skip "already installed at $resolved ($version)"
        return 0
    fi

    local asset=""
    case "$PLATFORM:$ARCH_TAG" in
        linux:x86_64)  asset="blood-browser-linux-x64.gz" ;;
        linux:aarch64) asset="blood-browser-linux-arm64.gz" ;;
        macos:aarch64) asset="blood-browser-macos-arm64.gz" ;;
        *)
            if [[ "$blood_only" == "true" ]]; then
                err "Blood has no release for $PLATFORM/$ARCH_TAG (supported: Linux x86_64/aarch64, macOS arm64)"
                return 1
            fi
            warn "Blood has no release for $PLATFORM/$ARCH_TAG; skipping Blood"
            return 0
            ;;
    esac

    ensure_bin_dir
    if [[ "$DRY_RUN" == "true" ]]; then
        if [[ "$FORCE" == "true" && -f "$target" ]]; then step "Would replace existing $binary (Force)"; fi
        step "Would download Blood $asset from GitHub release"
        return 0
    fi

    if [[ -d "$target" ]]; then
        err "Target path $target is a directory, not a file"
        return 1
    fi

    local tmpdir
    if ! tmpdir="$(mktemp -d "$INSTALL_BIN_DIR/.blood-browser-install.XXXXXX")"; then
        err "Could not create staging directory in $INSTALL_BIN_DIR"
        return 1
    fi
    trap 'if [[ -n "${tmpdir:-}" ]]; then rm -rf -- "$tmpdir" || true; fi' EXIT
    trap 'if [[ -n "${tmpdir:-}" ]]; then rm -rf -- "$tmpdir" || true; fi; exit 130' INT
    trap 'if [[ -n "${tmpdir:-}" ]]; then rm -rf -- "$tmpdir" || true; fi; exit 143' TERM
    local url="https://github.com/context-dot-dev/blood-browser/releases/latest/download/$asset"
    step "Downloading $asset"
    if ! curl -fsSL -o "$tmpdir/$asset" "$url"; then
        err "Could not download Blood. Check https://github.com/context-dot-dev/blood-browser/releases"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    if [[ ! -s "$tmpdir/$asset" ]]; then
        err "Downloaded Blood archive is missing or empty"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    local sums="$tmpdir/SHA256SUMS"
    if ! curl -fsSL -o "$sums" "${url%/*}/SHA256SUMS"; then
        err "Could not download Blood SHA256SUMS"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    if [[ ! -s "$sums" ]]; then
        err "Downloaded Blood SHA256SUMS is missing or empty"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    local expected_hash
    expected_hash="$(awk -v f="$asset" '$2 == f { print $1; exit }' "$sums" || true)"
    if [[ -z "$expected_hash" ]]; then
        err "No SHA-256 entry for $asset in SHA256SUMS"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    local actual_hash=""
    if command -v sha256sum >/dev/null 2>&1; then
        if ! actual_hash="$(sha256sum "$tmpdir/$asset" | awk '{print $1}')"; then
            err "Could not compute SHA-256 for $asset"
            rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
        fi
    elif command -v shasum >/dev/null 2>&1; then
        if ! actual_hash="$(shasum -a 256 "$tmpdir/$asset" | awk '{print $1}')"; then
            err "Could not compute SHA-256 for $asset"
            rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
        fi
    else
        err "No SHA-256 tool found (sha256sum or shasum)"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    actual_hash="$(printf '%s' "$actual_hash" | tr '[:upper:]' '[:lower:]')"
    expected_hash="$(printf '%s' "$expected_hash" | tr '[:upper:]' '[:lower:]')"
    if [[ "$actual_hash" != "$expected_hash" ]]; then
        err "SHA-256 checksum mismatch for $asset"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    local staged="$tmpdir/$binary"
    if ! gzip -dc "$tmpdir/$asset" > "$staged"; then
        err "Failed to decompress $asset"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    if [[ ! -s "$staged" ]]; then
        err "Downloaded Blood binary is missing or empty"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    if ! chmod +x "$staged"; then
        err "Failed to make Blood executable"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    local version=""
    if ! version="$("$staged" --version 2>&1)"; then
        err "Downloaded Blood binary failed to run"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    version="${version%%$'\n'*}"
    if [[ -z "$version" ]]; then
        err "Downloaded Blood binary reported no version"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    if ! mv -f "$staged" "$target"; then
        err "Failed to replace $binary at $target"
        rm -rf -- "$tmpdir" || true; trap - INT TERM EXIT; return 1
    fi
    rm -rf -- "$tmpdir" || true
    trap - INT TERM EXIT

    if [[ -f "$target" && -x "$target" && -s "$target" ]]; then
        ok "installed at $target ($version)"
        return 0
    else
        err "install failed — binary missing or empty at $target"
        return 1
    fi
}

# ---------------------------------------------------------------------------
# VerifyOnly 模式：只打印状态
# ---------------------------------------------------------------------------
show_status() {
    echo ""
    echo "============================================================"
    echo -e "  ${MAGENTA}Non-Chromium Browser Status${NC}"
    echo "============================================================"
    echo "  Platform:  $PLATFORM ($ARCH)"
    echo "  Install:   $INSTALL_BIN_DIR"
    echo "  Force:     $FORCE"
    echo "  DryRun:    $DRY_RUN"
    echo "============================================================"

    for name in Lightpanda Moli Obscura Blood; do
        local bin
        bin="$(printf '%s' "$name" | tr '[:upper:]' '[:lower:]')"
        [[ "$name" == "Blood" ]] && bin="blood-browser"
        if cmd_exists "$bin"; then
            echo -e "  ${OK}✅${NC} $name : $($bin --version 2>&1 | head -1)"
        else
            echo -e "  ${ERR}❌${NC} $name : not installed"
        fi
    done
    echo ""
}

# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------
show_status
[[ "$VERIFY_ONLY" == "true" ]] && exit 0

PASS=0; TOTAL=${#TARGETS[@]}
RESULTS=()
for t in "${TARGETS[@]}"; do
    rc=0
    case "$t" in
        Lightpanda|lightpanda) install_lightpanda || rc=$? ;;
        Moli|moli)             install_moli       || rc=$? ;;
        Obscura|obscura)       install_obscura    || rc=$? ;;
        Blood|blood)           install_blood      || rc=$? ;;
        *) echo "Unknown target: $t"; rc=1 ;;
    esac
    RESULTS+=("$rc")
    if [[ $rc -eq 0 ]]; then PASS=$((PASS+1)); fi
done

echo ""
echo "============================================================"
echo -e "  ${MAGENTA}Installation Summary${NC}"
echo "============================================================"
idx=0
for t in "${TARGETS[@]}"; do
    result="${RESULTS[$idx]:-1}"
    idx=$((idx+1))
    case "$t" in
        Lightpanda|lightpanda) cmd_exists lightpanda && echo -e "  ${OK}✅${NC} Lightpanda" || echo -e "  ${ERR}❌${NC} Lightpanda" ;;
        Moli|moli)             cmd_exists moli       && echo -e "  ${OK}✅${NC} Moli"       || echo -e "  ${ERR}❌${NC} Moli"       ;;
        Obscura|obscura)       cmd_exists obscura    && echo -e "  ${OK}✅${NC} Obscura"    || echo -e "  ${ERR}❌${NC} Obscura"    ;;
        Blood|blood)           if [[ "$result" -eq 0 ]]; then echo -e "  ${OK}✅${NC} Blood"; else echo -e "  ${ERR}❌${NC} Blood"; fi ;;
    esac
done
echo "------------------------------------------------------------"
printf "  %d / %d succeeded\n" "$PASS" "$TOTAL"
echo "============================================================"

[[ $PASS -eq $TOTAL ]] || exit 1
exit 0
