#!/usr/bin/env bash
# 단일 검증 명령(./gradlew check)을 실행한다. 로컬 게이트들이 공통으로 쓴다.
# 통과하면 아무것도 출력하지 않고 0, 실패하면 Gradle 출력을 stderr로 내보내고 1을 반환한다.
set -u
# 저장소 루트는 이 스크립트의 위치로 정한다. git rev-parse를 쓰지 않는 이유: git hook 안에서는
# GIT_DIR이 설정되어 있고, worktree에서는 그 값이 절대경로라 --show-toplevel이 현재 디렉터리를 돌려준다.
cd "$(dirname "$0")/.." || exit 1

out="$(./gradlew check -q 2>&1)"
status=$?
if [ $status -ne 0 ]; then
    # 실패 테스트 상세가 앞쪽에 나오므로 앞부분을 남긴다.
    printf '%s\n' "$out" | head -n 120 >&2
    exit 1
fi
