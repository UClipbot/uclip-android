#!/usr/bin/env bash
# 适用于 x86_64 Linux Mint / Ubuntu。构建基线为 JDK 17、Android API 36。
set -euo pipefail

usage() {
    echo "用法：bash scripts/setup-android.sh [--check | --env]"
    echo "默认安装缺少的依赖；--check 只检查；--env 输出当前 Bash 可加载的环境变量。"
}

mode=${1:-install}
if (( $# > 1 )); then usage >&2; exit 2; fi
case "$mode" in
    --help|-h) usage; exit 0 ;;
    install|--check|--env) ;;
    *) usage >&2; exit 2 ;;
esac

sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Android/Sdk"}}
api=36
build_tools=36.0.0
tools_dir="$sdk_root/cmdline-tools/19.0"
sdkmanager="$tools_dir/bin/sdkmanager"
jdk=/usr/lib/jvm/java-17-openjdk-amd64
if [[ -n ${JAVA_HOME:-} && -x "$JAVA_HOME/bin/javac" ]] &&
        [[ $("$JAVA_HOME/bin/javac" -version 2>&1) == "javac 17."* ]]; then
    jdk=$JAVA_HOME
fi

if [[ $mode == --env ]]; then
    printf 'export JAVA_HOME=%q\nexport ANDROID_HOME=%q\n' "$jdk" "$sdk_root"
    printf 'export PATH=%q:"$PATH"\n' "$jdk/bin:$tools_dir/bin:$sdk_root/platform-tools:$sdk_root/emulator"
    exit 0
fi

if [[ $(uname -sm) != 'Linux x86_64' ]] || ! command -v apt-get >/dev/null; then
    echo "此脚本适用于使用 apt 的 x86_64 Linux。" >&2
    exit 1
fi

check_environment() {
    local missing=0 file
    for file in "$jdk/bin/java" "$jdk/bin/javac" "$sdkmanager" \
            "$sdk_root/platform-tools/adb" "$sdk_root/build-tools/$build_tools/aapt2" \
            "$sdk_root/platforms/android-$api/android.jar"; do
        if [[ -s $file && ( -x $file || $file == *.jar ) ]]; then
            printf '就绪  %s\n' "$file"
        else
            printf '缺少  %s\n' "$file"
            missing=1
        fi
    done
    return "$missing"
}

if [[ $mode == --check ]]; then check_environment; exit; fi
if (( EUID == 0 )); then
    echo "请以日常开发用户运行，安装系统软件包时脚本会调用 sudo。" >&2
    exit 1
fi

packages=()
if [[ ! -x $jdk/bin/javac || ! -x $jdk/bin/java ]]; then packages+=(openjdk-17-jdk-headless); fi
if ! command -v curl >/dev/null; then packages+=(curl); fi
if ! command -v unzip >/dev/null; then packages+=(unzip); fi
if (( ${#packages[@]} )); then
    sudo apt-get update
    sudo apt-get install --no-install-recommends "${packages[@]}"
fi
export JAVA_HOME="$jdk" ANDROID_HOME="$sdk_root"
export PATH="$jdk/bin:$PATH"

if [[ ! -x $sdkmanager ]]; then
    if [[ -e $tools_dir ]]; then
        echo "已有目录 $tools_dir 缺少可执行的 sdkmanager，请检查该目录后重试。" >&2
        exit 1
    fi
    mkdir -p -- "$sdk_root/cmdline-tools"
    stage=$(mktemp -d -- "$sdk_root/cmdline-tools/.uclip-XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    archive="$stage/tools.zip"
    url=https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    sha256=7ec965280a073311c339e571cd5de778b9975026cfcbe79f2b1cdcb1e15317ee
    curl --fail --location --retry 3 --output "$archive" "$url"
    printf '%s  %s\n' "$sha256" "$archive" | sha256sum --check
    unzip -q "$archive" -d "$stage"
    mv -T -- "$stage/cmdline-tools" "$tools_dir"
fi

sdk_packages=()
if [[ ! -x $sdk_root/platform-tools/adb ]]; then sdk_packages+=(platform-tools); fi
if [[ ! -x $sdk_root/build-tools/$build_tools/aapt2 ]]; then sdk_packages+=("build-tools;$build_tools"); fi
if [[ ! -s $sdk_root/platforms/android-$api/android.jar ]]; then sdk_packages+=("platforms;android-$api"); fi
if (( ${#sdk_packages[@]} )); then
    "$sdkmanager" --sdk_root="$sdk_root" --install "${sdk_packages[@]}"
fi

check_environment
"$jdk/bin/javac" -version
"$sdk_root/platform-tools/adb" version
echo '环境已就绪。在项目根目录运行 source <(bash scripts/setup-android.sh --env) 即可在当前 Bash 中使用。'
