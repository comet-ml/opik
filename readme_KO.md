<div align="center"><b><a href="README.md">English</a> | <a href="readme_CN.md">简体中文</a> | <a href="readme_ES.md">Español</a> | <a href="readme_FR.md">Français</a> | <a href="readme_DE.md">Deutsch</a> | <a href="readme_JA.md">日本語</a> | <a href="readme_KO.md">한국어</a> | <a href="readme_AR.md">العربية</a></b></div>

> 참고: 이 파일은 AI로 기계 번역되었습니다. 번역 개선 제안을 환영합니다!

<h1 align="center" style="border-bottom: none">
    <div>
        <a href="https://www.comet.com/site/products/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=header_img&utm_campaign=opik"><picture>
            <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/logo-dark-mode.svg">
            <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/opik-logo.svg">
            <img alt="Comet Opik logo" src="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/opik-logo.svg" width="200" />
        </picture></a>
        <br>
        Opik: 오픈소스 LLM 관측성·평가·AI 에이전트 트레이싱
    </div>
</h1>
<p align="center">
<b>Opik은 AI 에이전트 트레이싱, LLM 평가, 프롬프트 관리, 프로덕션 모니터링을 위한 오픈소스 LLM 관측성·평가 플랫폼입니다.</b> <a href="https://www.comet.com?from=llm&utm_source=opik&utm_medium=github&utm_content=what_is_opik_link&utm_campaign=opik">Comet</a>이 만들었습니다. Apache-2.0 라이선스이며 플랫폼 전체를 무료로 셀프 호스팅할 수 있고, GitHub 스타는 20,000개가 넘습니다.
</p>

<div align="center">

[![Python SDK](https://img.shields.io/pypi/v/opik)](https://pypi.org/project/opik/)
[![License](https://img.shields.io/github/license/comet-ml/opik)](https://github.com/comet-ml/opik/blob/main/LICENSE)
[![Build](https://github.com/comet-ml/opik/actions/workflows/build_apps.yml/badge.svg)](https://github.com/comet-ml/opik/actions/workflows/build_apps.yml)
<!-- [![Quick Start](https://colab.research.google.com/assets/colab-badge.svg)](https://colab.research.google.com/github/comet-ml/opik/blob/main/apps/opik-documentation/documentation/docs/cookbook/opik_quickstart.ipynb) -->

</div>

<p align="center">
    <a href="https://www.comet.com/site/products/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=website_button&utm_campaign=opik"><b>웹사이트</b></a> •
    <a href="https://chat.comet.com"><b>Slack 커뮤니티</b></a> •
    <a href="https://x.com/Cometml"><b>Twitter</b></a> •
    <a href="https://www.comet.com/docs/opik/changelog"><b>변경 내역</b></a> •
    <a href="https://www.comet.com/docs/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=docs_button&utm_campaign=opik"><b>문서</b></a>
</p>

<p align="center"><sub>최종 업데이트: 2026-07-17</sub></p>

<div align="center" style="margin-top: 1em; margin-bottom: 1em;">
<a href="#-what-is-opik">🚀 Opik이란?</a> • <a href="#-quick-start">⚡ 빠른 시작</a> • <a href="#-how-opik-compares">📊 Opik 비교</a> • <a href="#-frequently-asked-questions">❓ FAQ</a> • <a href="#%EF%B8%8F-opik-server-installation">🛠️ Opik 서버 설치</a> • <a href="#-opik-client-sdk">💻 Opik 클라이언트 SDK</a> • <a href="#-logging-traces-with-integrations">📝 트레이스 기록</a><br>
<a href="#-llm-as-a-judge-metrics">🧑‍⚖️ LLM as a Judge</a> • <a href="#-evaluating-your-llm-application">🔍 애플리케이션 평가</a> • <a href="#-star-us-on-github">⭐ 스타 누르기</a> • <a href="#-contributing">🤝 기여하기</a>
</div>

<br>

[![Opik 플랫폼 스크린샷(썸네일)](readme-thumbnail-new.png)](https://www.comet.com/signup?from=llm&utm_source=opik&utm_medium=github&utm_content=readme_banner&utm_campaign=opik)

<a id="-what-is-opik"></a>

## 🚀 Opik이란?

Opik은 LLM 앱과 AI 에이전트를 만드는 팀을 위해, 개발 중 첫 트레이스부터 프로덕션 모니터링까지 LLM 애플리케이션의 전체 수명 주기를 다룹니다. 주요 제공 기능:

- **AI 에이전트 트레이싱과 관측성**: LLM 호출, 대화 기록, 에이전트 활동을 깊이 있게 트레이싱하고, 여러 단계로 동작하는 에이전트와 도구 호출을 전체 트레이스 트리로 보여 줍니다.
- **LLM 평가**: 데이터셋, 실험, 그리고 환각(hallucination) 탐지·모더레이션·RAG 평가를 위한 LLM-as-a-judge 지표를 제공합니다.
- **프롬프트·에이전트 최적화**: Opik Agent Optimizer SDK로 프롬프트와 에이전트를 개선합니다.
- **프로덕션급 모니터링**: 확장 가능한 대시보드와 온라인 평가 규칙을 제공합니다.
- **Opik Guardrails**: 안전하고 책임 있는 AI 관행을 구현하도록 돕는 기능입니다.
- **CI/CD 평가**: 커밋마다 LLM 파이프라인을 테스트하는 PyTest 연동입니다.

<br>

핵심 기능:

- **개발과 트레이싱:**
  - 개발과 프로덕션에서 모든 LLM 호출과 트레이스를 자세한 맥락과 함께 추적합니다([빠른 시작](https://www.comet.com/docs/opik/quickstart/?from=llm&utm_source=opik&utm_medium=github&utm_content=quickstart_link&utm_campaign=opik)).
  - 폭넓은 서드파티 연동으로 관측성을 쉽게 갖출 수 있습니다. 계속 늘어나는 프레임워크와 매끄럽게 연동되며, 널리 쓰이는 주요 프레임워크 다수를 기본 지원합니다(최근 추가된 **Google ADK**, **Autogen**, **Flowise AI** 포함). ([연동 목록](https://www.comet.com/docs/opik/integrations/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=integrations_link&utm_campaign=opik))
  - [Python SDK](https://www.comet.com/docs/opik/tracing/advanced/annotate_traces/#annotating-traces-and-spans-using-the-sdk?from=llm&utm_source=opik&utm_medium=github&utm_content=sdk_link&utm_campaign=opik)나 [UI](https://www.comet.com/docs/opik/tracing/advanced/annotate_traces/#annotating-traces-through-the-ui?from=llm&utm_source=opik&utm_medium=github&utm_content=ui_link&utm_campaign=opik)로 트레이스와 span에 피드백 점수를 달 수 있습니다.
  - [Prompt Playground](https://www.comet.com/docs/opik/development/prompt-playground)에서 프롬프트와 모델을 실험할 수 있습니다.

- **평가와 테스트**:
  - [데이터셋](https://www.comet.com/docs/opik/evaluation/advanced/manage_datasets/?from=llm&utm_source=opik&utm_medium=github&utm_content=datasets_link&utm_campaign=opik)과 [실험](https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm/?from=llm&utm_source=opik&utm_medium=github&utm_content=eval_link&utm_campaign=opik)으로 LLM 애플리케이션 평가를 자동화합니다.
  - [환각 탐지](https://www.comet.com/docs/opik/evaluation/metrics/hallucination/?from=llm&utm_source=opik&utm_medium=github&utm_content=hallucination_link&utm_campaign=opik), [모더레이션](https://www.comet.com/docs/opik/evaluation/metrics/moderation/?from=llm&utm_source=opik&utm_medium=github&utm_content=moderation_link&utm_campaign=opik), RAG 평가([Answer Relevance](https://www.comet.com/docs/opik/evaluation/metrics/answer_relevance/?from=llm&utm_source=opik&utm_medium=github&utm_content=alex_link&utm_campaign=opik), [Context Precision](https://www.comet.com/docs/opik/evaluation/metrics/context_precision/?from=llm&utm_source=opik&utm_medium=github&utm_content=context_link&utm_campaign=opik)) 같은 복잡한 작업에 강력한 LLM-as-a-judge 지표를 활용할 수 있습니다.
  - [PyTest 연동](https://www.comet.com/docs/opik/evaluation/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=pytest_link&utm_campaign=opik)으로 평가를 CI/CD 파이프라인에 넣을 수 있습니다.

- **프로덕션 모니터링과 최적화**:
  - 대량의 프로덕션 트레이스를 기록합니다. Opik은 대규모(하루 4천만 건 이상의 트레이스)를 고려해 설계되었습니다.
  - [Opik 대시보드](https://www.comet.com/docs/opik/tracing/dashboards/production_monitoring/?from=llm&utm_source=opik&utm_medium=github&utm_content=dashboard_link&utm_campaign=opik)에서 피드백 점수, 트레이스 수, 토큰 사용량을 시간 흐름에 따라 모니터링합니다.
  - LLM-as-a-Judge 지표를 쓰는 [온라인 평가 규칙](https://www.comet.com/docs/opik/production/online-evaluation/rules/?from=llm&utm_source=opik&utm_medium=github&utm_content=dashboard_link&utm_campaign=opik)으로 프로덕션의 문제를 찾아냅니다.
  - **Opik Agent Optimizer**와 **Opik Guardrails**로 프로덕션 LLM 애플리케이션을 지속적으로 개선하고 안전하게 운영합니다.

**누구를 위한 도구인가:** LLM 기반 에이전트를 만드는 ML 엔지니어, 프로토타입에서 프로덕션으로 넘어가는 AI 팀, 자체 환경에서 운영할 수 있는 오픈소스·셀프 호스팅 관측성이 필요한 엔지니어링 팀.

> **Opik에서 오픈소스가 중요한 이유:** Opik은 Apache-2.0 라이선스이며 무료로 셀프 호스팅할 수 있습니다. 클라이언트 SDK만이 아니라 백엔드를 포함한 플랫폼 전체가 대상입니다. 저장소에는 서버 백엔드, 웹 애플리케이션, 트레이싱, 데이터셋, 실험, 평가, 프롬프트 관리, 온라인 평가, 에이전트 최적화 구성 요소가 모두 Apache-2.0으로 들어 있습니다. 데이터를 외부로 내보내지 않고 자체 인프라 안에서 LLM 관측성을 운영할 수 있고, 엔터프라이즈 영업 상담도 필요하지 않습니다.

> [!TIP]
> 지금 Opik에 없는 기능이 필요하다면 새 [기능 요청](https://github.com/comet-ml/opik/issues/new/choose)을 올려 주세요 🚀

<br>

<a id="-quick-start"></a>

## ⚡ 빠른 시작

Python SDK를 설치하고 설정합니다.

```bash
pip install opik
opik configure
```

어떤 함수든 `@track` 데코레이터로 감싸면 트레이스 기록이 시작됩니다.

```python
from opik import track

@track
def my_function(input: str) -> str:
    return input
```

이제 `my_function`의 모든 호출이 중첩된 호출까지 포함해 Opik에 기록됩니다. 따라서 단일 LLM 호출뿐 아니라 에이전트와 파이프라인 전체의 트레이스에도 쓸 수 있습니다. TypeScript SDK와 다른 설정 방법은 [빠른 시작 가이드](https://www.comet.com/docs/opik/quickstart?from=llm&utm_source=opik&utm_medium=github&utm_content=quickstart_hero_link&utm_campaign=opik)를 참고하세요.

### 코딩 에이전트 연결

Claude Code, Cursor, VS Code Copilot, Codex, opencode가 채팅에서 트레이스를 읽고, 출력에 점수를 매기고, 평가를 실행하게 할 수 있습니다. 명령 하나로 설정되며, SDK 없이 [`uv`](https://docs.astral.sh/uv/)만 있으면 됩니다.

```bash
uvx opik mcp configure
```

[![Add to Cursor](https://cursor.com/deeplink/mcp-install-dark.svg)](https://cursor.com/en/install-mcp?name=opik-mcp&config=eyJ1cmwiOiJodHRwczovL3d3dy5jb21ldC5jb20vb3Bpay9hcGkvdjEvbWNwIn0%3D)
[![Install in VS Code](https://img.shields.io/badge/VS_Code-Install_Server-0098FF?style=flat-square&logo=visualstudiocode&logoColor=white)](https://insiders.vscode.dev/redirect/mcp/install?name=opik-mcp&config=%7B%22type%22%3A%22http%22%2C%22url%22%3A%22https%3A%2F%2Fwww.comet.com%2Fopik%2Fapi%2Fv1%2Fmcp%22%7D)

배지와 아래의 `add-mcp` 대안은 Opik Cloud용이고, 위 명령은 셀프 호스팅 배포도 처리합니다. Opik Cloud의 다른 MCP 클라이언트: `npx add-mcp https://www.comet.com/opik/api/v1/mcp --name opik-mcp`. 자세한 내용, 문제 해결, FAQ는 [MCP 서버 가이드](https://www.comet.com/docs/opik/mcp-server?utm_source=opik&utm_medium=github&utm_content=mcp_quickstart_link&utm_campaign=opik)에 있습니다.

<br>

<a id="-how-opik-compares"></a>

## 📊 Opik 비교

Opik은 **LLM 관측성 / AI 에이전트 평가** 분야에서 **LangSmith, Arize(Phoenix와 Arize AX), Weights & Biases(Weave), Langfuse, Braintrust**와 함께 경쟁합니다.

| 기능 | Opik | LangSmith | Phoenix | Arize AX | Weights & Biases (Weave) | Langfuse | Braintrust |
|---|---|---|---|---|---|---|---|
| 오픈소스 | 예, Apache-2.0(플랫폼 전체) | 아니요 | 소스 공개(Elastic License 2.0, OSI 미승인) | 아니요 | SDK·툴킷은 오픈소스, 자체 운영 플랫폼은 상용 라이선스 필요 | 핵심 플랫폼은 MIT 라이선스, 엔터프라이즈 모듈은 상용 | 아니요 |
| 셀프 호스팅 배포 | 예 | 엔터프라이즈 전용 | 예 | 엔터프라이즈 전용 | Weave 자체는 엔터프라이즈 전용 | 예, 핵심 기능 | 엔터프라이즈 전용 |
| 무료 등급(클라우드 또는 셀프 호스팅) | 예, 둘 다 | 예, 클라우드 | 예, 셀프 호스팅 | 예, 클라우드 | 예, 클라우드 | 예, 둘 다 | 예, 클라우드 |
| 에이전트·다단계 트레이싱 | 예 | 예 | 예 | 예 | 예 | 예 | 예 |
| LLM-as-a-judge 평가 | 예 | 예 | 예 | 예 | 예 | 예 | 예 |
| 프롬프트 관리 | 예 | 예 | 일부 | 일부 | 일부 | 예 | 예 |
| 프레임워크 독립 | 예 | 일부, LangChain 중심 | 예 | 예 | 예 | 예 | 예 |

**팀이 Opik을 선택하는 경우:** Opik의 관측성·평가·최적화 플랫폼 전체는 Apache-2.0 라이선스이며 무료로 셀프 호스팅할 수 있습니다. 셀프 호스팅에 엔터프라이즈 요금제가 필요한 폐쇄형 플랫폼과 달리 상용 라이선스 없이 배포할 수 있고, 프레임워크에 독립적이라 특정 에이전트 생태계에 묶이지 않습니다. 대안별로 셀프 호스팅과 라이선스가 어떻게 다른지는 위 표를 참고하세요.

<br>

<a id="-frequently-asked-questions"></a>

## ❓ 자주 묻는 질문

#### Opik은 오픈소스인가요?

Opik은 Apache 2.0 라이선스입니다. 서버, 웹 애플리케이션, 핵심 관측성·평가 기능을 상용 라이선스 없이 셀프 호스팅할 수 있습니다.

#### Opik을 셀프 호스팅할 수 있나요?

네. 문서에 안내된 셀프 호스팅 방법으로 로컬이나 자체 인프라에 배포할 수 있습니다.

#### Opik은 AI 에이전트 트레이싱을 지원하나요?

네. LLM 호출, 도구 실행, 검색 단계 등 에이전트 활동을 담은 다단계 트레이스를 기록합니다.

#### Opik은 LLM 평가를 지원하나요?

네. 데이터셋, 실험, 코드 기반 지표, LLM-as-a-judge 평가, 온라인 평가를 지원합니다.

#### Opik은 특정 에이전트 프레임워크에 묶여 있나요?

아니요. Opik은 프레임워크에 독립적이며, 자체 SDK, OpenTelemetry, 프레임워크별 연동을 지원합니다.

<br>

<a id="%EF%B8%8F-opik-server-installation"></a>

## 🛠️ Opik 서버 설치

몇 분이면 Opik 서버를 띄울 수 있습니다. 상황에 가장 잘 맞는 방법을 고르세요.

### 방법 1: Comet.com 클라우드(가장 쉬움, 권장)

설정 없이 바로 Opik을 쓸 수 있습니다. 빠르게 시작하고 관리 부담을 줄이고 싶을 때 적합합니다.

👉 [무료 Comet 계정 만들기](https://www.comet.com/signup?from=llm&utm_source=opik&utm_medium=github&utm_content=install_create_link&utm_campaign=opik)

### 방법 2: 완전한 제어를 위한 셀프 호스팅

자체 환경에 Opik을 배포합니다. 로컬 구성은 Docker, 확장이 필요하면 Kubernetes를 고르세요.

#### Docker Compose로 셀프 호스팅(로컬 개발·테스트용)

로컬 Opik 인스턴스를 띄우는 가장 간단한 방법입니다. 새 `./opik.sh` 설치 스크립트를 참고하세요.

Linux 또는 Mac 환경:

```bash
# Opik 저장소 클론
git clone https://github.com/comet-ml/opik.git

# 저장소로 이동
cd opik

# Opik 플랫폼 시작
./opik.sh
```

Windows 환경:

```powershell
# Opik 저장소 클론
git clone https://github.com/comet-ml/opik.git

# 저장소로 이동
cd opik

# Opik 플랫폼 시작
powershell -ExecutionPolicy ByPass -c ".\\opik.ps1"
```

**설치 스크립트 옵션**

`opik.sh`와 `opik.ps1` 스크립트는 다음 옵션을 지원합니다.

```bash
# Opik 전체 구성 시작(기본 동작)
./opik.sh

# 인프라 서비스만 시작(데이터베이스, 캐시 등)
./opik.sh --infra

# 인프라 + 백엔드 서비스 시작
./opik.sh --backend

# 어떤 프로필에서든 guardrails 켜기
./opik.sh --guardrails # Opik 전체 구성 + guardrails
./opik.sh --backend --guardrails # 인프라 + 백엔드 + guardrails

# 시작 전에 소스에서 컨테이너 빌드
./opik.sh --build

# 모든 컨테이너가 정상인지 확인
./opik.sh --verify

# 모든 컨테이너 중지
./opik.sh --stop

# 모든 컨테이너를 중지하고 Opik 데이터 볼륨을 모두 삭제
# 경고: 모든 OPIK 데이터가 삭제됩니다
./opik.sh --clean

# 사용 가능한 옵션 모두 보기
./opik.sh --help
```

문제가 생기면 `--help`나 `--info` 옵션을 사용하세요. 이제 Dockerfile은 보안 강화를 위해 컨테이너를 root가 아닌 사용자로 실행합니다. 모두 실행되면 브라우저에서 [localhost:5173](http://localhost:5173)에 접속하면 됩니다. 자세한 방법은 [로컬 배포 가이드](https://www.comet.com/docs/opik/self-host/local_deployment?from=llm&utm_source=opik&utm_medium=github&utm_content=self_host_link&utm_campaign=opik)를 참고하세요.

#### Kubernetes와 Helm으로 셀프 호스팅(확장 가능한 배포용)

프로덕션이나 대규모 셀프 호스팅 배포에서는 Helm 차트로 Kubernetes 클러스터에 Opik을 설치할 수 있습니다. 배지를 누르면 [Helm을 이용한 Kubernetes 설치 가이드](https://www.comet.com/docs/opik/self-host/kubernetes/#kubernetes-installation?from=llm&utm_source=opik&utm_medium=github&utm_content=kubernetes_link&utm_campaign=opik) 전체를 볼 수 있습니다.

[![Kubernetes](https://img.shields.io/badge/Kubernetes-%23326ce5.svg?&logo=kubernetes&logoColor=white)](https://www.comet.com/docs/opik/self-host/kubernetes/#kubernetes-installation?from=llm&utm_source=opik&utm_medium=github&utm_content=kubernetes_link&utm_campaign=opik)

<a id="-opik-client-sdk"></a>

## 💻 Opik 클라이언트 SDK

Opik은 Opik 서버와 통신하는 클라이언트 라이브러리와 REST API를 제공합니다. Python·TypeScript SDK와 함께 [OpenTelemetry](https://www.comet.com/docs/opik/tracing/opentelemetry/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=otel_link&utm_campaign=opik)를 공식 지원하므로, OpenTelemetry SDK가 있는 언어라면 [Java](https://www.comet.com/docs/opik/integrations/spring-ai?from=llm&utm_source=opik&utm_medium=github&utm_content=java_link&utm_campaign=opik), [Ruby](https://www.comet.com/docs/opik/integrations/opentelemetry-ruby-sdk?from=llm&utm_source=opik&utm_medium=github&utm_content=ruby_link&utm_campaign=opik), .NET을 포함해 어떤 언어든 Opik으로 트레이스를 보낼 수 있습니다. API와 SDK 레퍼런스는 [Opik 클라이언트 레퍼런스 문서](https://www.comet.com/docs/opik/reference/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=reference_link&utm_campaign=opik)를 참고하세요.

### Python SDK 빠른 시작

Python SDK 시작하기:

패키지 설치:

```bash
# pip로 설치
pip install opik

# 또는 uv로 설치
uv pip install opik
```

`opik configure` 명령으로 Python SDK를 설정합니다. 셀프 호스팅 인스턴스라면 Opik 서버 주소를, Comet.com이라면 API 키와 워크스페이스를 묻습니다.

```bash
opik configure
```

> [!TIP]
> Python 코드에서 `opik.configure(use_local=True)`를 호출해 로컬 셀프 호스팅 설치에 맞게 SDK를 설정하거나, Comet.com용 API 키와 워크스페이스를 직접 넘길 수도 있습니다. 다른 설정 옵션은 [Python SDK 문서](https://www.comet.com/docs/opik/python-sdk-reference/?from=llm&utm_source=opik&utm_medium=github&utm_content=python_sdk_docs_link&utm_campaign=opik)를 참고하세요.

이제 [Python SDK](https://www.comet.com/docs/opik/python-sdk-reference/?from=llm&utm_source=opik&utm_medium=github&utm_content=sdk_link2&utm_campaign=opik)로 트레이스를 기록할 준비가 되었습니다.

<a id="-logging-traces-with-integrations"></a>

### 📝 연동으로 트레이스 기록하기

트레이스를 기록하는 가장 쉬운 방법은 Opik이 직접 제공하는 연동 중 하나를 사용하는 것입니다. Opik은 최근 추가된 **Google ADK**, **Autogen**, **AG2**, **Flowise AI**를 포함해 다양한 프레임워크를 지원합니다.

| 연동 | 설명 | 문서 |
| --- | --- | --- |
| ADK | Google Agent Development Kit(ADK)의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/adk?utm_source=opik&utm_medium=github&utm_content=google_adk_link&utm_campaign=opik) |
| AG2 | AG2 LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/ag2?utm_source=opik&utm_medium=github&utm_content=ag2_link&utm_campaign=opik) |
| Agent Spec | Agent Spec 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/agentspec?utm_source=opik&utm_medium=github&utm_content=agentspec_link&utm_campaign=opik) |
| agentgateway | agentgateway LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/agentgateway?utm_source=opik&utm_medium=github&utm_content=agentgateway_link&utm_campaign=opik) |
| AIsuite | aisuite LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/aisuite?utm_source=opik&utm_medium=github&utm_content=aisuite_link&utm_campaign=opik) |
| Agno | Agno 에이전트 오케스트레이션 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/agno?utm_source=opik&utm_medium=github&utm_content=agno_link&utm_campaign=opik) |
| Anthropic | Anthropic LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/anthropic?utm_source=opik&utm_medium=github&utm_content=anthropic_link&utm_campaign=opik) |
| Autogen | Autogen 에이전트 워크플로의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/autogen?utm_source=opik&utm_medium=github&utm_content=autogen_link&utm_campaign=opik) |
| Bedrock | Amazon Bedrock LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/bedrock?utm_source=opik&utm_medium=github&utm_content=bedrock_link&utm_campaign=opik) |
| BeeAI (Python) | BeeAI Python 에이전트 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/beeai?utm_source=opik&utm_medium=github&utm_content=beeai_link&utm_campaign=opik) |
| BeeAI (TypeScript) | BeeAI TypeScript 에이전트 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/beeai-typescript?utm_source=opik&utm_medium=github&utm_content=beeai_typescript_link&utm_campaign=opik) |
| BytePlus | BytePlus LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/byteplus?utm_source=opik&utm_medium=github&utm_content=byteplus_link&utm_campaign=opik) |
| Claude Code | Opik 플러그인으로 Opik 스킬과 MCP 서버 제공 | [GitHub](https://github.com/comet-ml/opik-mcp) |
| Cloudflare Workers AI | Cloudflare Workers AI 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/cloudflare-workers-ai?utm_source=opik&utm_medium=github&utm_content=cloudflare_workers_ai_link&utm_campaign=opik) |
| Cohere | Cohere LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/cohere?utm_source=opik&utm_medium=github&utm_content=cohere_link&utm_campaign=opik) |
| CrewAI | CrewAI 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/crewai?utm_source=opik&utm_medium=github&utm_content=crewai_link&utm_campaign=opik) |
| Cursor | Cursor 대화의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/cursor?utm_source=opik&utm_medium=github&utm_content=cursor_link&utm_campaign=opik) |
| DeepSeek | DeepSeek LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/deepseek?utm_source=opik&utm_medium=github&utm_content=deepseek_link&utm_campaign=opik) |
| Dify | Dify 에이전트 실행의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/dify?utm_source=opik&utm_medium=github&utm_content=dify_link&utm_campaign=opik) |
| DSPY | DSPy 실행의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/dspy?utm_source=opik&utm_medium=github&utm_content=dspy_link&utm_campaign=opik) |
| Fireworks AI | Fireworks AI LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/fireworks-ai?utm_source=opik&utm_medium=github&utm_content=fireworks_ai_link&utm_campaign=opik) |
| Flowise AI | Flowise AI 비주얼 LLM 빌더의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/flowise?utm_source=opik&utm_medium=github&utm_content=flowise_link&utm_campaign=opik) |
| Gemini (Python) | Google Gemini LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/gemini?utm_source=opik&utm_medium=github&utm_content=gemini_link&utm_campaign=opik) |
| Gemini (TypeScript) | Google Gemini TypeScript SDK 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/gemini-typescript?utm_source=opik&utm_medium=github&utm_content=gemini_typescript_link&utm_campaign=opik) |
| Groq | Groq LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/groq?utm_source=opik&utm_medium=github&utm_content=groq_link&utm_campaign=opik) |
| Guardrails | Guardrails AI 검증의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/guardrails-ai?utm_source=opik&utm_medium=github&utm_content=guardrails_link&utm_campaign=opik) |
| Haystack | Haystack 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/haystack?utm_source=opik&utm_medium=github&utm_content=haystack_link&utm_campaign=opik) |
| Harbor | Harbor 벤치마크 평가 시도의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/harbor?utm_source=opik&utm_medium=github&utm_content=harbor_link&utm_campaign=opik) |
| Instructor | Instructor로 만든 LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/instructor?utm_source=opik&utm_medium=github&utm_content=instructor_link&utm_campaign=opik) |
| LangChain (Python) | LangChain LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/langchain?utm_source=opik&utm_medium=github&utm_content=langchain_link&utm_campaign=opik) |
| LangChain (JS/TS) | LangChain JavaScript/TypeScript 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/langchainjs?utm_source=opik&utm_medium=github&utm_content=langchainjs_link&utm_campaign=opik) |
| LangGraph | LangGraph 실행의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/langgraph?utm_source=opik&utm_medium=github&utm_content=langgraph_link&utm_campaign=opik) |
| Langflow | Langflow 비주얼 AI 빌더의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/langflow?utm_source=opik&utm_medium=github&utm_content=langflow_link&utm_campaign=opik) |
| LiteLLM | LiteLLM 모델 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/litellm?utm_source=opik&utm_medium=github&utm_content=litellm_link&utm_campaign=opik) |
| LiveKit Agents | LiveKit Agents AI 에이전트 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/livekit?utm_source=opik&utm_medium=github&utm_content=livekit_link&utm_campaign=opik) |
| LlamaIndex | LlamaIndex LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/llama_index?utm_source=opik&utm_medium=github&utm_content=llama_index_link&utm_campaign=opik) |
| Mastra | Mastra AI 워크플로 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/mastra?utm_source=opik&utm_medium=github&utm_content=mastra_link&utm_campaign=opik) |
| MCP Server (opik-mcp) | Model Context Protocol로 Claude Code, Cursor, VS Code에서 Opik 사용 | [문서](https://www.comet.com/docs/opik/integrations/mcp-server?utm_source=opik&utm_medium=github&utm_content=mcp_server_link&utm_campaign=opik) |
| Microsoft Agent Framework (Python) | Microsoft Agent Framework 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/microsoft-agent-framework?utm_source=opik&utm_medium=github&utm_content=agent_framework_link&utm_campaign=opik) |
| Microsoft Agent Framework (.NET) | Microsoft Agent Framework .NET 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/microsoft-agent-framework-dotnet?utm_source=opik&utm_medium=github&utm_content=agent_framework_dotnet_link&utm_campaign=opik) |
| Mistral AI | Mistral AI LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/mistral?utm_source=opik&utm_medium=github&utm_content=mistral_link&utm_campaign=opik) |
| n8n | n8n 워크플로 실행의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/n8n?utm_source=opik&utm_medium=github&utm_content=n8n_link&utm_campaign=opik) |
| Novita AI | Novita AI LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/novita-ai?utm_source=opik&utm_medium=github&utm_content=novita_ai_link&utm_campaign=opik) |
| Ollama | Ollama LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/ollama?utm_source=opik&utm_medium=github&utm_content=ollama_link&utm_campaign=opik) |
| OpenAI (Python) | OpenAI LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openai?utm_source=opik&utm_medium=github&utm_content=openai_link&utm_campaign=opik) |
| OpenAI (JS/TS) | OpenAI JavaScript/TypeScript 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openai-typescript?utm_source=opik&utm_medium=github&utm_content=openai_typescript_link&utm_campaign=opik) |
| OpenAI Agents | OpenAI Agents SDK 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openai_agents?utm_source=opik&utm_medium=github&utm_content=openai_agents_link&utm_campaign=opik) |
| OpenClaw | OpenClaw 에이전트 실행의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openclaw?utm_source=opik&utm_medium=github&utm_content=openclaw_link&utm_campaign=opik) |
| OpenRouter | OpenRouter LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openrouter?utm_source=opik&utm_medium=github&utm_content=openrouter_link&utm_campaign=opik) |
| OpenTelemetry | OpenTelemetry로 지원되는 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/tracing/opentelemetry/overview?utm_source=opik&utm_medium=github&utm_content=opentelemetry_link&utm_campaign=opik) |
| OpenWebUI | OpenWebUI 대화의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/openwebui?utm_source=opik&utm_medium=github&utm_content=openwebui_link&utm_campaign=opik) |
| Pipecat | Pipecat 실시간 음성 에이전트 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/pipecat?utm_source=opik&utm_medium=github&utm_content=pipecat_link&utm_campaign=opik) |
| Predibase | Predibase LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/predibase?utm_source=opik&utm_medium=github&utm_content=predibase_link&utm_campaign=opik) |
| Pydantic AI | PydanticAI 에이전트 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/pydantic-ai?utm_source=opik&utm_medium=github&utm_content=pydantic_ai_link&utm_campaign=opik) |
| Ragas | Ragas 평가의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/ragas?utm_source=opik&utm_medium=github&utm_content=ragas_link&utm_campaign=opik) |
| Semantic Kernel | Microsoft Semantic Kernel 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/semantic-kernel?utm_source=opik&utm_medium=github&utm_content=semantic_kernel_link&utm_campaign=opik) |
| Smolagents | Smolagents 에이전트의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/smolagents?utm_source=opik&utm_medium=github&utm_content=smolagents_link&utm_campaign=opik) |
| Spring AI | Spring AI 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/spring-ai?utm_source=opik&utm_medium=github&utm_content=spring_ai_link&utm_campaign=opik) |
| Strands Agents | Strands 에이전트 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/strands-agents?utm_source=opik&utm_medium=github&utm_content=strands_agents_link&utm_campaign=opik) |
| Together AI | Together AI LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/together-ai?utm_source=opik&utm_medium=github&utm_content=together_ai_link&utm_campaign=opik) |
| TrueFoundry | TrueFoundry AI Gateway LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/truefoundry?utm_source=opik&utm_medium=github&utm_content=truefoundry_link&utm_campaign=opik) |
| TypeSafe AI | TypeSafe AI(Jev) System One 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/typesafe?utm_source=opik&utm_medium=github&utm_content=typesafe_link&utm_campaign=opik) |
| Vercel AI SDK | Vercel AI SDK 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/vercel-ai-sdk?utm_source=opik&utm_medium=github&utm_content=vercel_ai_sdk_link&utm_campaign=opik) |
| VoltAgent | VoltAgent 에이전트 프레임워크 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/voltagent?utm_source=opik&utm_medium=github&utm_content=voltagent_link&utm_campaign=opik) |
| WatsonX | IBM watsonx LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/watsonx?utm_source=opik&utm_medium=github&utm_content=watsonx_link&utm_campaign=opik) |
| xAI Grok | xAI Grok LLM 호출의 트레이스 기록 | [문서](https://www.comet.com/docs/opik/integrations/xai-grok?utm_source=opik&utm_medium=github&utm_content=xai_grok_link&utm_campaign=opik) |

> [!TIP]
> 사용하는 프레임워크가 위 목록에 없다면 [이슈를 열거나](https://github.com/comet-ml/opik/issues) 연동을 담은 PR을 보내 주세요.

위 프레임워크를 쓰지 않는다면 `track` 함수 데코레이터로 [트레이스를 기록](https://www.comet.com/docs/opik/tracing/advanced/log_traces/?from=llm&utm_source=opik&utm_medium=github&utm_content=traces_link&utm_campaign=opik)할 수도 있습니다.

```python
import opik

opik.configure(use_local=True) # 로컬에서 실행

@opik.track
def my_llm_function(user_question: str) -> str:
    # LLM 코드 작성

    return "Hello"
```

> [!TIP]
> track 데코레이터는 모든 연동과 함께 쓸 수 있고, 중첩된 함수 호출도 추적할 수 있습니다.

<a id="-llm-as-a-judge-metrics"></a>

### 🧑‍⚖️ LLM as a Judge 지표

Python Opik SDK에는 LLM 애플리케이션 평가를 돕는 LLM as a judge 지표가 여럿 들어 있습니다. 자세한 내용은 [지표 문서](https://www.comet.com/docs/opik/evaluation/metrics/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=metrics_2_link&utm_campaign=opik)를 참고하세요.

이 지표들은 LiteLLM을 통해 LLM을 호출합니다. LiteLLM은 SDK의 선택적 의존성이므로 먼저 설치해야 합니다.

```bash
pip install "opik[evaluation]"
```

그런 다음 필요한 지표를 import하고 `score` 함수를 호출하면 됩니다.

```python
from opik.evaluation.metrics import Hallucination

metric = Hallucination()
score = metric.score(
    input="What is the capital of France?",
    output="Paris",
    context=["France is a country in Europe."]
)
print(score)
```

Opik에는 미리 만들어진 휴리스틱 지표도 여럿 있고, 직접 지표를 만들 수도 있습니다. 자세한 내용은 [지표 문서](https://www.comet.com/docs/opik/evaluation/metrics/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=metrics_3_link&utm_campaign=opik)를 참고하세요.

<a id="-evaluating-your-llm-application"></a>

### 🔍 LLM 애플리케이션 평가

Opik에서는 개발 중에 [데이터셋](https://www.comet.com/docs/opik/evaluation/advanced/manage_datasets/?from=llm&utm_source=opik&utm_medium=github&utm_content=datasets_2_link&utm_campaign=opik)과 [실험](https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm/?from=llm&utm_source=opik&utm_medium=github&utm_content=experiments_link&utm_campaign=opik)으로 LLM 애플리케이션을 평가할 수 있습니다. Opik 대시보드는 실험을 위한 개선된 차트를 제공하고 큰 트레이스도 잘 처리합니다. [PyTest 연동](https://www.comet.com/docs/opik/evaluation/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=pytest_2_link&utm_campaign=opik)으로 CI/CD 파이프라인 안에서 평가를 실행할 수도 있습니다.

<a id="-star-us-on-github"></a>

## ⭐ GitHub에서 스타 누르기

Opik이 유용했다면 스타를 눌러 주세요. 커뮤니티를 키우고 제품을 계속 개선하는 데 큰 힘이 됩니다.

<a href="https://github.com/comet-ml/opik">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://cdn.comet.com/opik/star-history/star-history-dark.svg" />
    <img alt="Star History Chart" src="https://cdn.comet.com/opik/star-history/star-history-light.svg" />
  </picture>
</a>

<a id="-contributing"></a>

## 🤝 기여하기

Opik에 기여하는 방법은 여러 가지입니다.

- [버그 리포트](https://github.com/comet-ml/opik/issues)와 [기능 요청](https://github.com/comet-ml/opik/issues) 올리기
- 문서를 검토하고 개선하는 [Pull Request](https://github.com/comet-ml/opik/pulls) 보내기
- Opik에 대해 발표하거나 글을 쓰고 [알려 주기](https://chat.comet.com)
- [인기 기능 요청](https://github.com/comet-ml/opik/issues?q=is%3Aissue+is%3Aopen+label%3A%22enhancement%22)에 추천을 눌러 지지 표시하기

기여 방법은 [기여 가이드](CONTRIBUTING.md)를 참고하세요.
