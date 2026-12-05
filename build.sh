#!/bin/bash
# EditBridge 构建脚本：直接用 CLion 自带的平台 jar 编译，不需要 Gradle、不需要联网。
set -e

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
# 版本号只从 plugin.xml 读，避免脚本里的名字和包里的版本对不上（0.1.1 时就出过这个错）
VERSION=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$PROJECT_DIR/resources/META-INF/plugin.xml" | head -1)
CLION="$(ls -d /Applications/CLion*.app 2>/dev/null | head -1)"
if [ -z "$CLION" ]; then
  echo "没找到 CLion.app"
  exit 1
fi
JDK="$CLION/Contents/jbr/Contents/Home"
echo "使用 JDK: $JDK"

BUILD="$PROJECT_DIR/build"
DIST="$PROJECT_DIR/dist"
rm -rf "$BUILD" "$DIST"
mkdir -p "$BUILD/classes" "$DIST/editbridge/lib"

# 1) 组装类路径：平台 jar + 所有内置插件的 jar
CP=""
for j in "$CLION"/Contents/lib/*.jar; do CP="$CP:$j"; done
for d in "$CLION"/Contents/plugins/*/lib; do
  for j in "$d"/*.jar; do CP="$CP:$j"; done
done
CP="${CP#:}"

# 2) 编译源码到 build/classes
echo "编译中…"
find "$PROJECT_DIR/src" -name '*.java' > "$BUILD/sources.txt"
"$JDK/bin/javac" --release 21 -encoding UTF-8 -nowarn -proc:none \
  -cp "$CP" -d "$BUILD/classes" @"$BUILD/sources.txt"

# 3) 把 plugin.xml 和图片资源一起打进 jar
cp -R "$PROJECT_DIR/resources/." "$BUILD/classes/"

# 4) 生成插件 jar
( cd "$BUILD/classes" && zip -qr "$DIST/editbridge/lib/editbridge.jar" . )

# 5) 打包成可安装的插件 zip
( cd "$DIST" && zip -qr "$PROJECT_DIR/editbridge-plugin-$VERSION.zip" editbridge )

echo ""
echo "构建完成：$PROJECT_DIR/editbridge-plugin-$VERSION.zip"
ls -lh "$PROJECT_DIR/editbridge-plugin-$VERSION.zip"