# OAuth 취소 E2E

이 suite는 #668의 제공자별 취소 경로를 독립 실행합니다. API 34 Google APIs 전용
에뮬레이터와 DEV Cognito 설정이 필요합니다. 브라우저의 기존 쿠키·계정 선택 상태는
실행 전에 확인합니다. 이미 인증된 브라우저가 자동으로 앱에 복귀하면 취소 테스트는
실패로 기록합니다.

```bash
python3 .maestro/scripts/run-tests.py --suite auth-cancel \
  --device emulator-5554 --configure-emulator \
  --apk app/build/outputs/apk/e2e/app-e2e.apk
```

카카오·구글 버튼으로 외부 브라우저를 연 다음 호스트 러너가 Chrome 전면 패키지와
제공자 주소 표시를 확인합니다. 제공자 이름만 보이는 Chrome 시작 화면은 통과하지
않습니다. Back 후 앱이 전면에 돌아왔는지 확인하고,
Maestro가 로그인 화면과 앱 데이터 유지 재실행을 검사합니다. 제공자 화면의 원문
UI dump, 스크린샷, logcat은 아티팩트에 저장하지 않습니다.

이 흐름은 로그인 실패를 의도적으로 일으키거나 서버 인증 성공을 검사하지
않습니다. #668의 실패 경로는 제공자별 통제 가능한 실패 조건이 확보된 뒤 별도
작업으로 남습니다. 실제 기기 실행 결과가 없으면 취소 경로도 완료로 표시하지 않습니다.

2026-12-20 전용 API 34 에뮬레이터 재실행에서 카카오·구글 모두
`auth-provider-screen-unconfirmed`로 실패했습니다. Chrome 전면과 제공자 이름만
확인한 이전 실행은 실제 제공자 페이지 진입 증거로 계산하지 않습니다. Chrome의
초기 화면·쿠키 상태를 확인하고 제공자 주소가 접근성 화면에 표시되는 환경에서
다시 실행해야 합니다.
