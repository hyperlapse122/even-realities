# EvenRealities 이관 결과

EvenRealities는 G2 안경과 R1 링용 비공식 SDK다. [원본의 기준 커밋](https://github.com/hyperlapse122/odd-realities-expo/tree/15e8ddfdfd4d1980e1d8b70ac7f482dd0fd9afce)에 있던 938개 파일을 전부 분류했다. **앱 기능과 테스트는 모두 옮겼고, iOS 전체 재실행과 최종 검증이 남아 있다.** [파일별 이관표](files.tsv), [테스트 대응표](tests.tsv), [양쪽 앱의 동작별 비교표](parity/native.tsv)에서 개별 항목의 상태를 확인할 수 있다.

## 구조와 결정

[Cargo 워크스페이스](../../Cargo.toml)의 크레이트 9개가 모두 [crates](../../crates) 아래에 있다. `apps/emulator` 디렉터리는 제거했다. [보드 모델](../../assets/renode), [시나리오](../../scenarios), [에뮬레이터 문서](../emulator), [검증 스크립트](../../scripts/emulator)를 각각 용도별로 옮겼다. [연구 기록](../../knowledge/docs/README.md)은 출처와 검증 한계를 함께 보존했다.

| 구성 요소 | 역할 |
| --- | --- |
| even-protocol, even-lc3 | G2·R1 코덱, 프레임, 서비스, 오디오 디코딩 |
| even-sdk, even-bindgen | 세션, 장치별 상태와 세대, 응답 매칭, 재시도, UniFFI와 바인딩 생성 |
| even-emulator-core, even-emulator-bridge | Renode 실행, 가상 시간, 원시 GATT 브리지 |
| even-emulator-cli, even-emulator-gpui | CLI, HTTP/SSE, stdio, 데스크톱 워크벤치 |
| even-testing | 호스트별 테스트 세션과 모바일 테스트용 제어 서버 |
| [Android](../../android), [Apple](../../apple) | BLE·권한·서비스 탐색, 공개 API, 네이티브 앱과 별도 소비자 프로젝트 |

당근의 공유 라이브러리 사례와 Mozilla Application Services에서 참고한 내용, 채택하지 않은 설계와 이유는 [아키텍처](architecture.md)에 기록했다. 모바일 SDK에서 호스트 전용 실행 엔진과 GPUI를 분리했다. 일반 SDK와 테스트 SDK가 각각 별도 배포물이다. 두 앱 모두 `dev.h82.evenrealities.example`을 쓴다. 기존 앱 ID의 샌드박스와 저장 공간은 공유하지 않는다.

## 로컬 설치

[도구와 펌웨어 준비](../../README.md#build-from-source)를 마친 macOS 개발 환경에서 실행한다. 펌웨어는 배포물에 포함하지 않는다.

```sh
python3 tools/bindings.py
(cd android && ./gradlew :sdk:publish :testing:publish :host-testing:publish)
python3 tools/packages.py --verify
```

소비자는 빌드로 생성한 `target/dist/packages/maven`을 Gradle 저장소로 추가하고 `dev.h82.evenrealities:evenrealities:0.2.0`을 사용한다. Android 기기 테스트는 `evenrealitiestesting`, macOS에서 실행하는 JVM 테스트는 `evenrealitieshosttesting`을 같은 그룹과 버전에서 선택한다. SwiftPM은 `apple` 경로에서 `EvenRealities`와 `EvenRealitiesTesting`을, `apple/HostTesting`에서 `EvenRealitiesHostTesting`을 가져온다. 이때 배포 디렉터리의 상대 경로와 링크를 유지한다.

### 앱에서 브리지 검색 시작

브리지에서 받은 GATT URL과 토큰을 전달한다. Android에서는 세션을 소유한 객체가 종료될 때 `sdk.close()`를 호출한다.

```kotlin
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.EvenRealities

val sdk = EvenRealities(EmulatorGattTransport(url, token))
sdk.startScan()
```

Swift에서는 메인 액터에서 클라이언트를 생성하고 상태를 관찰한다. 종료 시 `await client.close()`를 호출한다.

```swift
import EvenRealities
import Foundation

@MainActor
func start(url: URL, token: String) throws -> EvenRealitiesClient {
    let client = EvenRealitiesClient(transport: try EmulatorTransport(url: url, token: token))
    client.startScan()
    return client
}
```

### 호스트 테스트에서 펌웨어 제어

아래 예제는 각 테스트가 별도 세션을 열고 사용 후 정리한다. 호스트에 Renode와 허가받은 펌웨어가 필요하다.

```kotlin
import dev.h82.evenrealities.testing.EmulatorFixture
import org.junit.Test

class RingTest {
    @Test fun pair() {
        EmulatorFixture().use { fixture ->
            check("renode" in fixture.command("status"))
            fixture.command("r1.pairAuth")
        }
    }
}
```

```swift
import EvenRealitiesHostTesting
import Testing

@Test func pair() throws {
    try withEmulator { fixture in
        _ = try fixture.command("r1.pairAuth")
    }
}
```

휴대폰에서 실행하는 테스트는 호스트가 연 같은 세션의 제어 URL과 별도 토큰을 사용한다. [두 언어의 모바일 제어 예제](../emulator/consumer.md)와 [펌웨어 전송 API](firmware-transfers.md)를 참고한다. 앱에 테스트 제어 토큰을 전달하지 않는다.

## 확인한 범위

| 대상 | 결과 |
| --- | --- |
| 원본 파일 | 그대로 이전 231개, 재작성 479개, 통합 81개, 제외 144개, 일부 이전 3개 |
| 원본 테스트 선언 | 1,039개 중 이관 1039개, 일부 이관 0개, 미이관 0개 |
| 위에 포함된 에뮬레이터 Vitest·Bun 테스트 | 80개 중 이관 80개, 일부 이관 0개, 미이관 0개 |
| Android | 43개 경로와 154개 ID 일치. 개별 실행 확인 154개, 연결 후 개별 검증 대기 0개, 부분 구현 0개, 플랫폼 제한 0개, 미구현 0개 |
| iOS | 43개 경로와 154개 ID 일치. 개별 실행 확인 154개, 연결 후 개별 검증 대기 0개, 부분 구현 0개, 플랫폼 제한 0개, 미구현 0개 |
| Rust | 공통 SDK, 브리지, GPUI를 포함한 오프라인 Clippy 검사 통과. 워크스페이스 전체 실행과 개별 재시험은 [검증표](verification.md)에 구분했다. |
| 소스 독립성 | 별도 체크아웃에서 기존 오프라인 Cargo 캐시와 빈 타깃 디렉터리를 사용했다. Rust 591개 통과, 41개 건너뜀. R1 두 버전 비교는 별도 실행해 통과했다. |
| Android 앱과 SDK | 펌웨어를 사용하는 Kotlin 테스트 480개가 모두 통과했다. 기기에서 실행하는 테스트 7개와 마이크 수정 뒤 다시 확인한 동작 29개도 통과했다. |
| iOS 앱과 SDK | `1f03c55`에서 Swift 테스트 382개가 모두 통과했다. 이후 수정한 코드에서는 단위 테스트와 링 업데이트 화면만 다시 확인했다. 전체 테스트와 154개 동작의 일괄 실행은 아직 다시 하지 않았다. |
| 펌웨어 | [기본 시나리오 6개, 80단계](evidence/scenarios.json), [G2 부팅 시험 5개](evidence/g2-core-install.json), [양쪽 렌즈의 두 버전 업데이트](evidence/g2-websocket-install.json)가 통과했다. [오류 응답과 R1 전송](evidence/updates.json)은 별도로 기록했다. |
| 독립 소비자 | 로컬 패키지로 Android 앱·테스트 APK를 빌드하고 Kotlin/JVM 호스트 시험과 Swift 소비자를 실행했다. macOS 독립 호스트 XCTest 11개가 통과했다. |

[Android 기록](../../android/VERIFICATION.md)과 [iOS 기록](../../apple/VERIFICATION.md)에 실제로 실행한 UI 조작과 빌드만 확인한 동작을 구분했다. iOS에서 [오프라인 페어링 50.62초 경과 기록](../../apple/evidence/mobile21-pairing-autonomous.json)은 앱의 G2 연결 표시와 펌웨어의 인증 상태를 확인했다. 이 실행에서 렌즈별 연결 상태는 따로 수집하지 않았다. 두 플랫폼 모두 검색 시작·중지, G2 양쪽과 R1 연결, 밝기 80 전송을 확인했다. Android에서는 알림 허용 목록 전송·추가·초기화도 확인했다. 별도의 Rust 테스트에서 세 장치 재연결, 기존 연결에서 G2 재인증, 이벤트와 펌웨어 응답을 확인했다.

R1 업데이트는 원본과 동일하게 부트로더 구간을 모델로 처리한다. 업데이트 전후에는 실제 응용 펌웨어를 실행하고 재부팅과 저장소 재개방 후 인증을 검증했다. G2는 손상된 블록과 재시도 외에 Rust 세션으로 양쪽 렌즈의 두 업데이트 경로를 완료했다. 앱 화면에서는 G2 업데이트를 시작하고 펌웨어가 첫 응답을 보내는 데까지 확인했다. G2 전체 설치와 실제 R1 전송은 Swift SDK 테스트로 끝까지 확인했다.

## 확인하지 못한 범위

- 실물 장치의 Bluetooth 동작은 확인하지 않았다. 필요한 장치, 버전, 시나리오, 증거는 [실물 BLE 검증 이슈](https://github.com/hyperlapse122/even-realities/issues/1)에 적었다. 나머지 소프트웨어 작업은 이 이슈로 넘기지 않았다.
- AI, 음성 인식, 건강 추론은 앱에서 직접 선택한 로컬 데모로 실행했다. 외부 서비스에는 연결하지 않았고, 펌웨어 응답을 데모로 대신하지도 않았다.
- 실제 휴대전화 마이크로 녹음한 소리는 시험하지 않았다. 두 플랫폼 모두 준비한 음성 샘플을 사용했다.
- 공식 앱에서 추출한 메시지 정의 362개는 [저장소에 있다](../../knowledge/specs/proto/README.md). 이 가운데 공개 코드에서 확인한 318개는 에뮬레이터에 내장했고, 환경 변수로 지정하면 전체 정의를 대신 사용한다. 정의가 있다고 해서 펌웨어의 해당 기능까지 모두 확인했다는 뜻은 아니다.

[명령별 검증 결과와 실패 내역](verification.md), [결정 기록](decisions.tsv)을 함께 확인한다. `python3 tools/migration.py`로 구조를 검사할 수 있다. `python3 tools/migration.py --require-complete`는 남은 항목을 발견해 현재 종료 코드 1을 반환한다.
