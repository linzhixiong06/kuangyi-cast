#!/bin/sh
# 下载 C/C++ 依赖（固定版本）并打补丁，首次编译前运行一次
set -e
cd "$(dirname "$0")/app/src/main/cpp"
mkdir -p third_party
get() { # 目录 地址 提交号
  [ -d "third_party/$1/.git" ] || git init -q "third_party/$1"
  git -C "third_party/$1" fetch -q --depth 1 "$2" "$3"
  git -C "third_party/$1" checkout -q -f FETCH_HEAD
}
get UxPlay https://github.com/FDH2/UxPlay.git df67c212a433cf6dda3676dd40c097900d24e645
get libplist https://github.com/libimobiledevice/libplist.git f41b1ea67045e0c09339974d83e389972d84f166
get openssl-cmake https://github.com/viaduck/openssl-cmake.git 4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8
get ffmpeg https://github.com/FFmpeg/FFmpeg.git 38b88335f99e76ed89ff3c93f877fdefce736c13
for p in patches/UxPlay/*.patch; do git -C third_party/UxPlay apply --unidiff-zero "$PWD/$p"; done
echo "依赖准备好了"
