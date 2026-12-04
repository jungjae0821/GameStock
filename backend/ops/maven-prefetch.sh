#!/usr/bin/env bash
# CI에서 Maven 의존성을 미리 받는다.
# Maven Central(repo.maven.apache.org)이 GitHub 런너에 429를 돌려주면 같은 곳으로 다시 요청해도 계속 막힌다.
# 그래서 첫 시도가 실패하면 Google이 운영하는 Maven Central 미러로 바꿔서 다시 받는다.
# 미러 설정은 ~/.m2/settings.xml에 남으므로 뒤이은 빌드 단계도 같은 미러를 쓴다.
set -uo pipefail
cd "$(dirname "$0")/.."

use_google_mirror() {
  mkdir -p "$HOME/.m2"
  cat > "$HOME/.m2/settings.xml" <<'XML'
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>google-maven-central</id>
      <name>Google Maven Central mirror</name>
      <url>https://maven-central.storage-download.googleapis.com/maven2/</url>
      <mirrorOf>central</mirrorOf>
    </mirror>
  </mirrors>
</settings>
XML
  echo '::warning::Maven Central 대신 Google 미러로 바꿔서 받습니다.'
}

for attempt in 1 2 3; do
  if mvn --batch-mode --no-transfer-progress -U dependency:go-offline; then
    exit 0
  fi
  echo "::warning::Maven 의존성 받기 실패 ($attempt/3)"
  if [ "$attempt" -eq 1 ]; then
    use_google_mirror
  elif [ "$attempt" -lt 3 ]; then
    sleep 20
  fi
done
echo '::warning::미리 받기는 실패했어요. 빌드 단계에서 한 번 더 시도합니다.'
