# 실제 로그아웃 E2E

이 독립 suite는 #616의 로그아웃·재실행 조건만 검사합니다. 준비 단계는 #609의
DEV 전용 계정 AppAuth 세션을 복원합니다. UI에서는 설정 → 로그아웃 → 확인을
실제로 누르고, `clearState: false`로 로그인 화면 전환과 재실행 상태를 검사합니다.
마지막에 호스트가 실행하는 fixture cleanup과 앱 데이터 삭제는 테스트 단언 이후입니다.

```bash
export MAESTRO_FIXTURE_START_DATE=2026-10-01
python3 .maestro/scripts/run-with-session.py \
  "$HOME/.config/undabang-e2e/maestro-session.json" --suite auth-logout \
  --device emulator-5554 --configure-emulator \
  --apk app/build/outputs/apk/e2e/app-e2e.apk
```

기기에는 실제 DEV 서비스 연결과 가입된 전용 계정이 필요합니다. 날짜는 해당 계정의
실제 fixture 시작일을 사용합니다. Cognito 종료 브라우저의 세션 삭제 자체는
이 플로우에서 검증하지 않으며, 앱의 로컬 로그인 상태를 검사합니다. 구글·카카오
로그인 성공, 미가입 회원가입, 외부 인증 취소·실패도 별도 작업입니다.

실제 기기 통과 기록이 생기기 전에는 이 suite를 완료로 표시하지 않습니다.
