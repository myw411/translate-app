# 현장 통역

영어 발표를 듣고, 안내판을 읽고, 부스에서 나눈 질문과 답변을 다시 찾기 위한 Android 앱입니다. 강의와 대화는 저장 방식을 다르게 두고, 사진과 메모는 방문 이름으로 묶습니다.

**첫 실기기 검증판** · Git 태그 `v0.2.0-alpha.1` · Android 앱 버전 `0.2` (코드 2)

갤럭시 S20 FE에서 확인했습니다. 음성 인식이 숫자를 잘못 읽거나 카메라가 주변 글자까지 인식할 수 있습니다. 가격과 시간은 원문을 확인하고, 텍스트를 다시 사용할 때는 TXT를 권장합니다.

[설계](DESIGN.md) · [기술 선택](docs/decisions/001-local-processing.md) · [실기기 테스트](docs/testing/s20-fe-alpha-1.md) · [변경 이력](CHANGELOG.md)

## 첫 실행

아래 빌드 절차로 APK를 만든 뒤 ARM64 Android 9 이상 기기에 설치합니다. 이전 버전의 기록이 있다면 같은 서명으로 업데이트합니다. 앱 삭제 시 내부 기록도 삭제됩니다. 처음에는 Wi-Fi를 연결해 **오프라인 준비됨**을 확인하고 두 언어의 듣기를 각각 한 번 실행합니다. 처음 사용하는 음성 모델은 압축을 푸는 시간이 필요합니다. 화면의 준비 표시는 번역 모델 상태입니다. 네트워크가 없는 환경에서의 전체 동작은 검증이 남아 있습니다.

## 현장 사용

- **강의**에서 방문명을 정하고 듣기를 시작합니다. 소리가 잠시 멈춰도 듣기를 유지합니다. 강의의 확정 문장은 자동 기록합니다. 종료는 듣기 중지 또는 알림의 중지를 누릅니다.
- **대화**는 한국어 질문을 말하고 중지한 뒤 영어 방향으로 바꿔 답변을 듣습니다. 또는 **입력**에서 질문을 타이핑하고 답변 듣기로 넘어갑니다. 문답마다 중지 후 **핵심 문답 검토**에서 필요한 질문과 답변만 편집해 저장하세요. 임시 문답은 최근 600자 범위로 제한될 수 있습니다.
- **카메라**는 화면 고정 또는 앨범 선택 후 **기록**을 누르면 축소 사진과 텍스트를 저장합니다. 다음 부스에서는 방문명을 바꿉니다.
- 방문명 옆 **메모**에서 별도 관찰을 기록합니다. 기업명과 IR 후보·VICA 아이디어 표시를 자유롭게 조합하고 상세의 **메모·표시**에서 수정할 수 있습니다.

## 저녁에 자료 가져오기

1. **기록 → GPT용 TXT**에서 날짜별로 원하는 항목을 선택합니다. 전체·방문·IR·VICA 버튼으로 일괄 선택 후 개별 행을 조정할 수 있습니다.
2. **선택한 항목 저장**을 누르고 휴대폰의 다운로드 폴더 또는 PC에서도 접근 가능한 문서 저장소를 선택합니다.
3. 외부 분석이 필요하면 저장된 TXT에서 개인정보와 공개할 수 없는 내용을 먼저 제거한 뒤 직접 첨부합니다. 사진이 필요한 경우에만 **JPG 저장** 또는 **사진 포함 PDF**를 이용합니다. [기록 분석 예시](docs/record-review.md)를 참고하세요.

앱은 파일을 자동 전송하지 않습니다. 음성·이미지·텍스트 처리는 기기에서 이루어집니다. ML Kit는 모델 업데이트와 사용·성능 지표 전송을 수행할 수 있습니다. [ML Kit 안내](https://developers.google.com/ml-kit/terms)

## Windows 빌드

JDK 17과 Android SDK 36을 설치하고 SDK 위치를 ANDROID_HOME 또는 local.properties의 sdk.dir로 지정합니다.

```powershell
.\prepare-models.ps1
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

APK 경로는 `app/build/outputs/apk/debug/app-debug.apk`입니다. 저장소에는 앱 소스와 빌드에 필요한 파일을 포함합니다. 음성 모델 두 개는 준비 스크립트로 받아 APK에 포함하며, ML Kit 번역 모델은 기기에서 준비합니다.

## 외부 구성 요소

| 항목 | 버전 및 출처 | 고지 |
|---|---|---|
| 음성 인식 | [Vosk](https://alphacephei.com/vosk/models) 영어 소형 0.15, 한국어 소형 0.22 | [모델 안내](app/src/main/assets/MODELS.txt) · [Apache 2.0](app/src/main/assets/APACHE-2.0.txt) |
| 글꼴 | [Pretendard Medium](https://github.com/orioncactus/pretendard) | [SIL Open Font License 1.1](app/src/main/assets/Pretendard-LICENSE.txt) |
| 빌드 | [Gradle](https://github.com/gradle/gradle) Wrapper JAR 2.10, 실행 배포판 9.1.0 | [공식 체크섬](https://gradle.org/release-checksums/) · [Apache 2.0](app/src/main/assets/APACHE-2.0.txt) |

CameraX, ML Kit 등 앱 의존성의 정확한 버전은 [빌드 설정](app/build.gradle)에 있습니다.
