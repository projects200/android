# 기존 회원 로그인 E2E

`auth-login` suite는 #666의 구글 기존 회원 경로를 실행합니다. API 34
Google APIs 전용 DEV 에뮬레이터와 e2e APK가 필요합니다. 일반 CI와 `all`에서는
사람이 제공자 인증을 완료할 수 없으므로 이 suite를 실행하지 않습니다.

가입 완료된 **구글 DEV 전용 계정**을 준비하고, 해당 서버 회원 ID를
`MAESTRO_AUTH_GOOGLE_MEMBER_ID`로 전달합니다.
비밀번호·토큰·인증 코드는 저장소, Maestro 변수, 명령 인자에 넣지 않습니다. 제공자
화면에서 계정 소유자가 직접 입력합니다. 추가 인증이나 CAPTCHA가 나오면 건너뛰지
않고 해당 실행을 미검증으로 기록합니다.

```bash
MAESTRO_AUTH_GOOGLE_MEMBER_ID=... \
  python3 .maestro/scripts/run-tests.py --suite auth-login --device emulator-5554 \
  --configure-emulator --apk app/build/outputs/apk/e2e/app-e2e.apk
```

러너는 앱 데이터를 지웁니다. 실제 로그인 버튼을 눌러 Chrome 전면과
구글 제공자 주소를 확인한 뒤, 사용자가 에뮬레이터에서 인증을 완료할 때까지 기다립니다.
Chrome 시작 화면에 구글 이름만 보이는 상태는 제공자 진입으로 처리하지 않습니다.
앱 복귀와 메인 탭을 확인하고, 앱의 E2E `export`가 서버에서 검증한 회원 ID를
기대값과 비교한 뒤 앱 데이터 유지 재실행도 검사합니다. 인증 화면의 UI dump,
스크린샷, logcat, Maestro debug 파일은 아티팩트에 보관하지 않습니다. 보고서에는
고정 실패 코드만 남습니다.

앱 `pm clear`는 Chrome 쿠키와 계정 선택을 지우지 않습니다. 실행 전에 전용
에뮬레이터의 브라우저 프로필과 계정 선택 상태를 확인합니다. 기존 쿠키가 로그인
절차를 자동으로 끝내면 같은 계정으로 실제 인증되었는지 회원 ID 검증을 거치되,
깨끗한 브라우저 로그인 입력을 검증한 실행으로 보고하지 않습니다. 운영 계정은
사용하지 않습니다. 카카오 로그인 성공 경로는 계정이 준비되지 않아 미검증입니다.
실제 DEV 계정으로 구글 플로우를 통과하고 카카오 범위를 정하기 전까지 #666을
완료로 표시하지 않습니다.
