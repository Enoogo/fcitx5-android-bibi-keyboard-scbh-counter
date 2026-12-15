#!/usr/bin/env bash
# 拉取本仓库需要的原生依赖源码（等价于 `git submodule update --init` 的 5 个目录）。
#
# 本仓库是 fork，未把 submodule 的 gitlink 一起提交，因此这里直接按上游
# fcitx5-android-bibi-keyboard 锁定的 commit 用 tarball 拉取（比 git clone 稳，也快）。
#
# 用法：
#   ./fetch-native-deps.sh                # 默认直连 GitHub
#   PROXY=https://your-proxy/ ./fetch-native-deps.sh  # 可选代理
set -e

ROOT=$(cd "$(dirname "$0")" && pwd)
PROXY=${PROXY-}

fetch() {
    name=$1
    repo=$2
    path=$3
    sha=$4
    dest="$ROOT/$path"
    rm -rf "$dest"
    mkdir -p "$dest"
    echo "==> $name ($repo@${sha:0:8})"
    curl -fL --retry 3 -o "/tmp/$name.tar.gz" \
        "${PROXY}https://codeload.github.com/$repo/tar.gz/$sha"
    tar xzf "/tmp/$name.tar.gz" -C "$dest" --strip-components=1
}

fetch fcitx5 fcitx/fcitx5 \
    lib/fcitx5/src/main/cpp/fcitx5 16465b04f675105da9fde14e7087984bdc07a146
fetch prebuilt fcitx5-android/prebuilt \
    lib/fcitx5/src/main/cpp/prebuilt 86ce2c95d42f1132746fbf60c278193aa1f4b758
fetch libime fcitx/libime \
    lib/libime/src/main/cpp/libime 7b638a433815ed7a29d9bcb8d59aed7366bd3b28
fetch fcitx5-chinese-addons fcitx/fcitx5-chinese-addons \
    lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons 9614900b591d180315144b14c529be756fa0e4da
fetch fcitx5-lua fcitx/fcitx5-lua \
    lib/fcitx5-lua/src/main/cpp/fcitx5-lua 05db9ee519d448a64ccbe216044e8e0342e8c536

# libime 内部还有一个 kenlm 子模块（CMake 会直接引用它的源码）
fetch kenlm kpu/kenlm \
    lib/libime/src/main/cpp/libime/src/libime/core/kenlm 4cb443e60b7bf2c0ddf3c745378f76cb59e254e5

# Fail on patch drift.
git -C "$ROOT" apply --directory=lib/libime/src/main/cpp/libime native/ime.patch
git -C "$ROOT" apply --directory=lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons native/addons.patch
echo "原生依赖拉取完成。"
