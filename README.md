# 팜수르의 술집

지옥의 술집에서 팜수르와 술 대결을 펼치는 Minecraft Java Edition 26.3 Fabric 팬 모드입니다. 지옥 출입증을 사용하면 팜수르가 플레이어의 손을 잡고 술집으로 안내합니다. 플레이어는 카운터 앞 의자에 앉고 팜수르는 맞은편에 서서 잔을 고릅니다. 상대가 먼저 최대 취기에 닿으면 이깁니다.

이 저장소에서는 제작에 사용한 소스 코드와 플레이 영상을 공개합니다. 모드 배포는 하지 않습니다.

## 플레이 영상

술집 입장부터 잔 선택과 음용 후 점수 집계까지 실제 마인크래프트에서 녹화했습니다. [유튜브에서 플레이 영상 보기](https://youtu.be/c38JZgDN9Ug)

## 소스와 테스트

- `src/main`에는 술 대결 규칙, 코인, 입장과 귀환 처리가 있습니다.
- `src/client`에는 술집 화면, 카메라, 애니메이션 재생과 화면 효과가 있습니다.
- `src/test`에는 도수 추첨, 배율, 취기 정산과 코인 규칙의 단위 테스트가 있습니다.

대상 환경은 Minecraft Java Edition 26.3, Java 25, Fabric Loader 0.20.1, Fabric API 0.167.0+26.3입니다. Windows PowerShell에서 다음 명령으로 서버·클라이언트 소스를 컴파일하고 단위 테스트를 실행할 수 있습니다. [Fabric API 배포 페이지](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.167.0%2B26.3/)

```powershell
.\gradlew.bat compileJava compileClientJava test
```

## 크레딧

| 역할 | 이름 |
|---|---|
| 기획·플레이테스트 | 미오르 (Meeor) |
| 팜수르 3D 모델·기존 대기 모션 | 낑깡 (kkingkkang) |
| Fabric 모드 제작·구현 | OpenAI Codex |

이 프로젝트는 《PUKEY GODDESS SHOT TRICK》(영문명 *Drunken Goddess Reflux*)의 **비공식 팬메이드 작품**입니다. 원작은 Alliance Arts와 WHO YOU가 개발하고 Alliance Arts가 배급했습니다. 원작 게임과 캐릭터의 저작권은 Alliance Arts Inc. 및 해당 권리자에게 있습니다. [원작 Steam 페이지](https://store.steampowered.com/app/4150720/PUKEY_GODDESS_SHOT_TRICK/?l=koreana) · [Alliance Arts 팬 콘텐츠 가이드라인](https://alliance-arts.co.jp/en/news-detail/2794/)

영상 속 화면의 영문과 숫자에는 Xiaomi의 MiSans Latin Semibold를 사용했습니다. [MiSans 공식 페이지](https://hyperos.mi.com/font/en/details/latin/)
