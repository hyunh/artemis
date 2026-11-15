#!/usr/bin/env bash
# 단일 검증 명령(./gradlew check)을 실행한다. 로컬 게이트들이 공통으로 쓴다.
# 통과하면 아무것도 출력하지 않고 0, 실패하면 Gradle 출력을 stderr로 내보내고 1을 반환한다.
set -u
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)" || exit 1

out="$(./gradlew check -q 2>&1)"
status=$?
if [ $status -ne 0 ]; then
    # 실패 테스트 상세가 앞쪽에 나오므로 앞부분을 남긴다.
    printf '%s\n' "$out" | head -n 120 >&2
    exit 1
fi
