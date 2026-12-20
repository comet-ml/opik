<div align="center"><b><a href="README.md">English</a> | <a href="readme_CN.md">简体中文</a> | <a href="readme_ES.md">Español</a> | <a href="readme_FR.md">Français</a> | <a href="readme_DE.md">Deutsch</a> | <a href="readme_JA.md">日本語</a> | <a href="readme_KO.md">한국어</a> | <a href="readme_AR.md">العربية</a></b></div>

> ملاحظة: تُرجم هذا الملف آليًا بمساعدة الذكاء الاصطناعي. نرحّب باقتراحات تحسين الترجمة!

<h1 align="center" style="border-bottom: none">
    <div>
        <a href="https://www.comet.com/site/products/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=header_img&utm_campaign=opik"><picture>
            <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/logo-dark-mode.svg">
            <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/opik-logo.svg">
            <img alt="Comet Opik logo" src="https://raw.githubusercontent.com/comet-ml/opik/refs/heads/main/apps/opik-documentation/documentation/static/img/opik-logo.svg" width="200" />
        </picture></a>
        <br>
        منصة Opik مفتوحة المصدر لقابلية مراقبة نماذج LLM وتقييمها وتتبّع وكلاء الذكاء الاصطناعي
    </div>
</h1>
<p align="center">
<b>تُعدّ Opik المنصة مفتوحة المصدر لقابلية مراقبة (observability) نماذج اللغة الكبيرة (LLM) وتقييمها، وهي تخدم تتبّع وكلاء الذكاء الاصطناعي، وتقييم نماذج LLM، وإدارة الموجّهات (prompts)، ومراقبة بيئة الإنتاج.</b> طوّرتها شركة <a href="https://www.comet.com?from=llm&utm_source=opik&utm_medium=github&utm_content=what_is_opik_link&utm_campaign=opik">Comet</a>. وهي مرخّصة بموجب Apache-2.0، ويمكن استضافة المنصة كاملةً استضافةً ذاتية مجانًا، ولها أكثر من 20,000 نجمة على GitHub.
</p>

<div align="center">

[![Python SDK](https://img.shields.io/pypi/v/opik)](https://pypi.org/project/opik/)
[![License](https://img.shields.io/github/license/comet-ml/opik)](https://github.com/comet-ml/opik/blob/main/LICENSE)
[![Build](https://github.com/comet-ml/opik/actions/workflows/build_apps.yml/badge.svg)](https://github.com/comet-ml/opik/actions/workflows/build_apps.yml)
<!-- [![Quick Start](https://colab.research.google.com/assets/colab-badge.svg)](https://colab.research.google.com/github/comet-ml/opik/blob/main/apps/opik-documentation/documentation/docs/cookbook/opik_quickstart.ipynb) -->

</div>

<p align="center">
    <a href="https://www.comet.com/site/products/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=website_button&utm_campaign=opik"><b>الموقع</b></a> •
    <a href="https://chat.comet.com"><b>مجتمع Slack</b></a> •
    <a href="https://x.com/Cometml"><b>Twitter</b></a> •
    <a href="https://www.comet.com/docs/opik/changelog"><b>سجل التغييرات</b></a> •
    <a href="https://www.comet.com/docs/opik/?from=llm&utm_source=opik&utm_medium=github&utm_content=docs_button&utm_campaign=opik"><b>التوثيق</b></a>
</p>

<p align="center"><sub>آخر تحديث: 2026-07-17</sub></p>

<div align="center" style="margin-top: 1em; margin-bottom: 1em;">
<a href="#-what-is-opik">🚀 ما هي Opik؟</a> • <a href="#-quick-start">⚡ البدء السريع</a> • <a href="#-how-opik-compares">📊 مقارنة Opik بغيرها</a> • <a href="#-frequently-asked-questions">❓ الأسئلة الشائعة</a> • <a href="#%EF%B8%8F-opik-server-installation">🛠️ تثبيت خادم Opik</a> • <a href="#-opik-client-sdk">💻 حزمة SDK لعميل Opik</a> • <a href="#-logging-traces-with-integrations">📝 تسجيل الآثار</a><br>
<a href="#-llm-as-a-judge-metrics">🧑‍⚖️ LLM بدور الحَكَم</a> • <a href="#-evaluating-your-llm-application">🔍 تقييم تطبيقك</a> • <a href="#-star-us-on-github">⭐ ادعمنا بنجمة</a> • <a href="#-contributing">🤝 المساهمة</a>
</div>

<br>

[![لقطة شاشة لمنصة Opik (صورة مصغّرة)](readme-thumbnail-new.png)](https://www.comet.com/signup?from=llm&utm_source=opik&utm_medium=github&utm_content=readme_banner&utm_campaign=opik)

<a id="-what-is-opik"></a>

## 🚀 ما هي Opik؟

تغطي Opik دورة حياة تطبيقات LLM كاملةً، من أول أثر (trace) في مرحلة التطوير إلى المراقبة في بيئة الإنتاج، للفرق التي تبني تطبيقات LLM ووكلاء الذكاء الاصطناعي. من أبرز ما تقدّمه:

- **تتبّع وكلاء الذكاء الاصطناعي وقابلية المراقبة**: تتبّع معمّق لاستدعاءات LLM، وتسجيل المحادثات، ونشاط الوكلاء، مع أشجار آثار كاملة للوكلاء متعددي الخطوات واستدعاءات الأدوات.
- **تقييم LLM**: مجموعات بيانات (datasets)، وتجارب، ومقاييس LLM-as-a-judge (نموذج LLM بدور الحَكَم) لكشف الهلوسة، والإشراف على المحتوى (moderation)، وتقييم RAG.
- **تحسين الموجّهات والوكلاء**: حزمة Opik Agent Optimizer SDK لتحسين الموجّهات والوكلاء.
- **مراقبة جاهزة لبيئة الإنتاج**: لوحات معلومات قابلة للتوسّع وقواعد تقييم مباشر (online evaluation).
- **حواجز الحماية في Opik (Opik Guardrails)**: ميزات تساعدك على تطبيق ممارسات آمنة ومسؤولة في الذكاء الاصطناعي.
- **التقييم ضمن CI/CD**: تكامل مع PyTest لاختبار مسارات LLM عند كل إيداع (commit).

<br>

من أبرز القدرات:

- **التطوير والتتبّع:**
  - تتبّع كل استدعاءات LLM والآثار مع سياق تفصيلي أثناء التطوير وفي بيئة الإنتاج ([البدء السريع](https://www.comet.com/docs/opik/quickstart/?from=llm&utm_source=opik&utm_medium=github&utm_content=quickstart_link&utm_campaign=opik)).
  - تكاملات واسعة مع أدوات خارجية لقابلية مراقبة سهلة: تكامل سلس مع قائمة متنامية من أُطر العمل، مع دعم مدمج لكثير من أكبرها وأشهرها (ومنها إضافات حديثة مثل **Google ADK** و**Autogen** و**Flowise AI**). ([التكاملات](https://www.comet.com/docs/opik/integrations/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=integrations_link&utm_campaign=opik))
  - إضافة درجات الملاحظات (feedback scores) إلى الآثار والنطاقات (spans) عبر [Python SDK](https://www.comet.com/docs/opik/tracing/advanced/annotate_traces/#annotating-traces-and-spans-using-the-sdk?from=llm&utm_source=opik&utm_medium=github&utm_content=sdk_link&utm_campaign=opik) أو [واجهة المستخدم](https://www.comet.com/docs/opik/tracing/advanced/annotate_traces/#annotating-traces-through-the-ui?from=llm&utm_source=opik&utm_medium=github&utm_content=ui_link&utm_campaign=opik).
  - تجربة الموجّهات والنماذج في [Prompt Playground](https://www.comet.com/docs/opik/development/prompt-playground).

- **التقييم والاختبار**:
  - أتمتة تقييم تطبيق LLM الخاص بك باستخدام [مجموعات البيانات](https://www.comet.com/docs/opik/evaluation/advanced/manage_datasets/?from=llm&utm_source=opik&utm_medium=github&utm_content=datasets_link&utm_campaign=opik) و[التجارب](https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm/?from=llm&utm_source=opik&utm_medium=github&utm_content=eval_link&utm_campaign=opik).
  - الاستفادة من مقاييس LLM-as-a-judge القوية في المهام المعقّدة مثل [كشف الهلوسة](https://www.comet.com/docs/opik/evaluation/metrics/hallucination/?from=llm&utm_source=opik&utm_medium=github&utm_content=hallucination_link&utm_campaign=opik)، و[الإشراف على المحتوى](https://www.comet.com/docs/opik/evaluation/metrics/moderation/?from=llm&utm_source=opik&utm_medium=github&utm_content=moderation_link&utm_campaign=opik)، وتقييم RAG ([Answer Relevance](https://www.comet.com/docs/opik/evaluation/metrics/answer_relevance/?from=llm&utm_source=opik&utm_medium=github&utm_content=alex_link&utm_campaign=opik)، [Context Precision](https://www.comet.com/docs/opik/evaluation/metrics/context_precision/?from=llm&utm_source=opik&utm_medium=github&utm_content=context_link&utm_campaign=opik)).
  - دمج التقييمات في مسار CI/CD لديك عبر [تكامل PyTest](https://www.comet.com/docs/opik/evaluation/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=pytest_link&utm_campaign=opik).

- **المراقبة والتحسين في بيئة الإنتاج**:
  - تسجيل أحجام كبيرة من آثار بيئة الإنتاج: صُمّمت Opik للتوسّع (أكثر من 40 مليون أثر يوميًا).
  - مراقبة درجات الملاحظات، وعدد الآثار، واستهلاك الرموز (tokens) عبر الزمن في [لوحة معلومات Opik](https://www.comet.com/docs/opik/tracing/dashboards/production_monitoring/?from=llm&utm_source=opik&utm_medium=github&utm_content=dashboard_link&utm_campaign=opik).
  - استخدام [قواعد التقييم المباشر](https://www.comet.com/docs/opik/production/online-evaluation/rules/?from=llm&utm_source=opik&utm_medium=github&utm_content=dashboard_link&utm_campaign=opik) مع مقاييس LLM-as-a-Judge لاكتشاف مشكلات بيئة الإنتاج.
  - الاستفادة من **Opik Agent Optimizer** و**Opik Guardrails** لتحسين تطبيقات LLM لديك وتأمينها باستمرار في بيئة الإنتاج.

**لمن صُمّمت:** لمهندسي تعلّم الآلة (ML) الذين يبنون وكلاء يعتمدون على LLM، ولفرق الذكاء الاصطناعي التي تنتقل من النموذج الأوّلي إلى بيئة الإنتاج، ولفرق الهندسة التي تحتاج إلى قابلية مراقبة مفتوحة المصدر وقابلة للاستضافة الذاتية تعمل في بيئتها الخاصة.

> **لماذا يهمّ كونها مفتوحة المصدر:** منصة Opik مرخّصة بموجب Apache-2.0 ويمكن استضافتها ذاتيًا مجانًا: المنصة كاملةً بما فيها الواجهة الخلفية (backend)، لا مجرد حزمة SDK للعميل. يضم المستودع مكوّنات الواجهة الخلفية للخادم، وتطبيق الويب، والتتبّع، ومجموعات البيانات، والتجارب، والتقييمات، وإدارة الموجّهات، والتقييم المباشر، وتحسين الوكلاء، وكلها بموجب Apache-2.0. يمكنك تشغيل قابلية مراقبة LLM داخل بنيتك التحتية دون أن تغادر أي بيانات بيئتك، ودون الحاجة إلى التواصل مع فريق مبيعات Enterprise.

> [!TIP]
> إذا كنت تبحث عن ميزة غير موجودة في Opik اليوم، فافتح [طلب ميزة](https://github.com/comet-ml/opik/issues/new/choose) جديدًا 🚀

<br>

<a id="-quick-start"></a>

## ⚡ البدء السريع

ثبّت حزمة Python SDK واضبط إعداداتها:

```bash
pip install opik
opik configure
```

غلّف أي دالة بالمزخرف (decorator) `@track` لتبدأ تسجيل الآثار:

```python
from opik import track

@track
def my_function(input: str) -> str:
    return input
```

يُسجَّل الآن كل استدعاء للدالة `my_function` في Opik، بما في ذلك الاستدعاءات المتداخلة، لذا يصلح هذا لآثار الوكلاء والمسارات (pipelines) الكاملة، لا لاستدعاءات LLM المفردة فقط. راجع [دليل البدء السريع](https://www.comet.com/docs/opik/quickstart?from=llm&utm_source=opik&utm_medium=github&utm_content=quickstart_hero_link&utm_campaign=opik) لحزمة TypeScript SDK وخيارات الإعداد الأخرى.

### اربط وكيل البرمجة الخاص بك

اسمح لأدوات مثل Claude Code أو Cursor أو VS Code Copilot أو Codex أو opencode بقراءة آثارك، ومنح المخرجات درجات، وتشغيل التقييمات من نافذة المحادثة. يكفي أمر واحد لإعداد ذلك. يحتاج إلى [`uv`](https://docs.astral.sh/uv/) ولا يحتاج إلى SDK:

```bash
uvx opik mcp configure
```

[![Add to Cursor](https://cursor.com/deeplink/mcp-install-dark.svg)](https://cursor.com/en/install-mcp?name=opik-mcp&config=eyJ1cmwiOiJodHRwczovL3d3dy5jb21ldC5jb20vb3Bpay9hcGkvdjEvbWNwIn0%3D)
[![Install in VS Code](https://img.shields.io/badge/VS_Code-Install_Server-0098FF?style=flat-square&logo=visualstudiocode&logoColor=white)](https://insiders.vscode.dev/redirect/mcp/install?name=opik-mcp&config=%7B%22type%22%3A%22http%22%2C%22url%22%3A%22https%3A%2F%2Fwww.comet.com%2Fopik%2Fapi%2Fv1%2Fmcp%22%7D)

تستهدف الشارتان أعلاه والبديل `add-mcp` أدناه خدمة Opik Cloud؛ أما الأمر السابق فيدعم أيضًا عمليات النشر المستضافة ذاتيًا. لعملاء MCP الآخرين على Opik Cloud: `npx add-mcp https://www.comet.com/opik/api/v1/mcp --name opik-mcp`. التفاصيل وحل المشكلات والأسئلة الشائعة في [دليل خادم MCP](https://www.comet.com/docs/opik/mcp-server?utm_source=opik&utm_medium=github&utm_content=mcp_quickstart_link&utm_campaign=opik).

<br>

<a id="-how-opik-compares"></a>

## 📊 مقارنة Opik بغيرها

تنافس Opik في فئة **قابلية مراقبة LLM / تقييم وكلاء الذكاء الاصطناعي** إلى جانب **LangSmith وArize (Phoenix وArize AX) وWeights & Biases (Weave) وLangfuse وBraintrust**.

| القدرة | Opik | LangSmith | Phoenix | Arize AX | Weights & Biases (Weave) | Langfuse | Braintrust |
|---|---|---|---|---|---|---|---|
| مفتوحة المصدر | نعم، Apache-2.0 (المنصة كاملةً) | لا | شيفرة متاحة للاطلاع (Elastic License 2.0، غير معتمدة من OSI) | لا | حزمة SDK/أدوات مفتوحة المصدر؛ المنصة المُدارة ذاتيًا تتطلّب رخصة تجارية | المنصة الأساسية بترخيص MIT؛ وحدات تجارية للمؤسسات | لا |
| النشر المستضاف ذاتيًا | نعم | خطة Enterprise فقط | نعم | خطة Enterprise فقط | خطة Enterprise فقط بالنسبة إلى Weave نفسها | نعم، المنصة الأساسية | خطة Enterprise فقط |
| خطة مجانية (سحابية أو مستضافة ذاتيًا) | نعم، كلتاهما | نعم، سحابية | نعم، مستضافة ذاتيًا | نعم، سحابية | نعم، سحابية | نعم، كلتاهما | نعم، سحابية |
| تتبّع الوكلاء / الخطوات المتعددة | نعم | نعم | نعم | نعم | نعم | نعم | نعم |
| التقييم بأسلوب LLM-as-a-judge | نعم | نعم | نعم | نعم | نعم | نعم | نعم |
| إدارة الموجّهات | نعم | نعم | جزئيًا | جزئيًا | جزئيًا | نعم | نعم |
| مستقلة عن أُطر العمل | نعم | جزئيًا، مبنية حول LangChain | نعم | نعم | نعم | نعم | نعم |

**متى تختار الفرق Opik:** منصة Opik الكاملة لقابلية المراقبة والتقييم والتحسين مرخّصة بموجب Apache-2.0 ويمكن استضافتها ذاتيًا مجانًا. وعلى خلاف المنصات المغلقة التي يتطلّب نشرها المستضاف ذاتيًا خطة Enterprise، يمكن نشر Opik دون رخصة تجارية، وهي مستقلة عن أُطر العمل فلا تقيّدك بمنظومة وكلاء واحدة. راجع الجدول أعلاه لمعرفة مواضع الاختلاف في الاستضافة الذاتية والترخيص بين البدائل.

<br>

<a id="-frequently-asked-questions"></a>

## ❓ الأسئلة الشائعة

#### هل منصة Opik مفتوحة المصدر؟

منصة Opik مرخّصة بموجب Apache 2.0. ويمكن استضافة خادمها وتطبيق الويب وقدراتها الأساسية في قابلية المراقبة والتقييم ذاتيًا دون رخصة تجارية.

#### هل يمكنني استضافة Opik ذاتيًا؟

نعم. يمكن نشر Opik محليًا أو على بنيتك التحتية الخاصة باستخدام خيارات الاستضافة الذاتية الموثّقة.

#### هل تدعم Opik تتبّع وكلاء الذكاء الاصطناعي؟

نعم. تلتقط Opik آثارًا متعددة الخطوات تشمل استدعاءات LLM، وتنفيذ الأدوات، وخطوات الاسترجاع، وغيرها من نشاط الوكلاء.

#### هل تدعم Opik تقييم LLM؟

نعم. تدعم Opik مجموعات البيانات، والتجارب، والمقاييس المعتمدة على الشيفرة، والتقييم بأسلوب LLM-as-a-judge، والتقييم المباشر.

#### هل ترتبط Opik بإطار عمل معيّن للوكلاء؟

لا. فهي مستقلة عن أُطر العمل، وتدعم حزمة SDK الخاصة بها، وOpenTelemetry، والتكاملات الخاصة بكل إطار عمل.

<br>

<a id="%EF%B8%8F-opik-server-installation"></a>

## 🛠️ تثبيت خادم Opik

شغّل خادم Opik الخاص بك في دقائق. اختر الخيار الأنسب لاحتياجاتك:

### الخيار 1: سحابة Comet.com (الأسهل والموصى به)

احصل على وصول فوري إلى Opik دون أي إعداد. خيار مثالي للبدء السريع وصيانة بلا عناء.

👉 [أنشئ حسابًا مجانيًا على Comet](https://www.comet.com/signup?from=llm&utm_source=opik&utm_medium=github&utm_content=install_create_link&utm_campaign=opik)

### الخيار 2: الاستضافة الذاتية لـ Opik للتحكّم الكامل

انشر Opik في بيئتك الخاصة. اختر بين Docker للإعدادات المحلية أو Kubernetes للتوسّع.

#### الاستضافة الذاتية باستخدام Docker Compose (للتطوير والاختبار المحليين)

هذه أبسط طريقة لتشغيل نسخة محلية من Opik. لاحظ سكربت التثبيت الجديد `./opik.sh`:

على Linux أو Mac:

```bash
# استنساخ مستودع Opik
git clone https://github.com/comet-ml/opik.git

# الانتقال إلى المستودع
cd opik

# تشغيل منصة Opik
./opik.sh
```

على Windows:

```powershell
# استنساخ مستودع Opik
git clone https://github.com/comet-ml/opik.git

# الانتقال إلى المستودع
cd opik

# تشغيل منصة Opik
powershell -ExecutionPolicy ByPass -c ".\\opik.ps1"
```

**خيارات سكربت التثبيت**

يدعم السكربتان `opik.sh` و`opik.ps1` الخيارات الآتية:

```bash
# تشغيل حزمة Opik كاملةً (السلوك الافتراضي)
./opik.sh

# تشغيل خدمات البنية التحتية فقط (قواعد البيانات، والتخزين المؤقت وغيرها)
./opik.sh --infra

# تشغيل البنية التحتية + خدمات الواجهة الخلفية
./opik.sh --backend

# تفعيل حواجز الحماية مع أي ملف تعريف (profile)
./opik.sh --guardrails # حواجز الحماية مع حزمة Opik كاملةً
./opik.sh --backend --guardrails # حواجز الحماية مع البنية التحتية + الواجهة الخلفية

# بناء الحاويات من المصدر قبل التشغيل
./opik.sh --build

# التحقق من سلامة كل الحاويات
./opik.sh --verify

# إيقاف كل الحاويات
./opik.sh --stop

# إيقاف كل الحاويات وحذف كل وحدات تخزين بيانات Opik
# تحذير: ستُحذف كل بيانات Opik
./opik.sh --clean

# عرض كل الخيارات المتاحة
./opik.sh --help
```

استخدم `--help` أو `--info` لحل المشكلات. أصبحت ملفات Dockerfile تضمن تشغيل الحاويات بمستخدمين غير الجذر (non-root) لتعزيز الأمان. وبعد أن يعمل كل شيء، افتح [localhost:5173](http://localhost:5173) في متصفحك! للتعليمات التفصيلية، راجع [دليل النشر المحلي](https://www.comet.com/docs/opik/self-host/local_deployment?from=llm&utm_source=opik&utm_medium=github&utm_content=self_host_link&utm_campaign=opik).

#### الاستضافة الذاتية باستخدام Kubernetes وHelm (لعمليات النشر القابلة للتوسّع)

لعمليات النشر في بيئة الإنتاج أو الاستضافة الذاتية على نطاق أوسع، يمكن تثبيت Opik على عنقود (cluster) Kubernetes باستخدام مخطط Helm الخاص بنا. انقر الشارة لقراءة [دليل تثبيت Kubernetes باستخدام Helm](https://www.comet.com/docs/opik/self-host/kubernetes/#kubernetes-installation?from=llm&utm_source=opik&utm_medium=github&utm_content=kubernetes_link&utm_campaign=opik) كاملًا.

[![Kubernetes](https://img.shields.io/badge/Kubernetes-%23326ce5.svg?&logo=kubernetes&logoColor=white)](https://www.comet.com/docs/opik/self-host/kubernetes/#kubernetes-installation?from=llm&utm_source=opik&utm_medium=github&utm_content=kubernetes_link&utm_campaign=opik)

<a id="-opik-client-sdk"></a>

## 💻 حزمة SDK لعميل Opik

توفّر Opik مجموعة من مكتبات العميل وواجهة REST API للتعامل مع خادم Opik. ويشمل ذلك حزم SDK للغتي Python وTypeScript، إضافةً إلى دعم رسمي لـ [OpenTelemetry](https://www.comet.com/docs/opik/tracing/opentelemetry/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=otel_link&utm_campaign=opik): أي لغة لها OpenTelemetry SDK، ومنها [Java](https://www.comet.com/docs/opik/integrations/spring-ai?from=llm&utm_source=opik&utm_medium=github&utm_content=java_link&utm_campaign=opik) و[Ruby](https://www.comet.com/docs/opik/integrations/opentelemetry-ruby-sdk?from=llm&utm_source=opik&utm_medium=github&utm_content=ruby_link&utm_campaign=opik) و.NET، يمكنها إرسال الآثار إلى Opik. للاطلاع على المراجع التفصيلية للواجهة البرمجية وحزم SDK، راجع [التوثيق المرجعي لعميل Opik](https://www.comet.com/docs/opik/reference/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=reference_link&utm_campaign=opik).

### البدء السريع مع Python SDK

للبدء مع Python SDK:

ثبّت الحزمة:

```bash
# التثبيت باستخدام pip
pip install opik

# أو التثبيت باستخدام uv
uv pip install opik
```

اضبط Python SDK بتشغيل الأمر `opik configure`، وسيطلب منك عنوان خادم Opik (للنسخ المستضافة ذاتيًا) أو مفتاح API ومساحة العمل (لـ Comet.com):

```bash
opik configure
```

> [!TIP]
> يمكنك أيضًا استدعاء `opik.configure(use_local=True)` من شيفرة Python لضبط حزمة SDK على العمل مع تثبيت محلي مستضاف ذاتيًا، أو تمرير مفتاح API وبيانات مساحة العمل مباشرةً لـ Comet.com. راجع [توثيق Python SDK](https://www.comet.com/docs/opik/python-sdk-reference/?from=llm&utm_source=opik&utm_medium=github&utm_content=python_sdk_docs_link&utm_campaign=opik) لمزيد من خيارات الإعداد.

أصبحت الآن جاهزًا لبدء تسجيل الآثار باستخدام [Python SDK](https://www.comet.com/docs/opik/python-sdk-reference/?from=llm&utm_source=opik&utm_medium=github&utm_content=sdk_link2&utm_campaign=opik).

<a id="-logging-traces-with-integrations"></a>

### 📝 تسجيل الآثار عبر التكاملات

أسهل طريقة لتسجيل الآثار هي استخدام أحد تكاملاتنا المباشرة. تدعم Opik مجموعة واسعة من أُطر العمل، ومنها إضافات حديثة مثل **Google ADK** و**Autogen** و**AG2** و**Flowise AI**:

| التكامل | الوصف | التوثيق |
| --------------------- | ------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| ADK | تسجيل آثار Google Agent Development Kit (ADK) | [التوثيق](https://www.comet.com/docs/opik/integrations/adk?utm_source=opik&utm_medium=github&utm_content=google_adk_link&utm_campaign=opik) |
| AG2 | تسجيل آثار استدعاءات AG2 LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/ag2?utm_source=opik&utm_medium=github&utm_content=ag2_link&utm_campaign=opik) |
| Agent Spec | تسجيل آثار استدعاءات Agent Spec | [التوثيق](https://www.comet.com/docs/opik/integrations/agentspec?utm_source=opik&utm_medium=github&utm_content=agentspec_link&utm_campaign=opik) |
| agentgateway | تسجيل آثار استدعاءات agentgateway LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/agentgateway?utm_source=opik&utm_medium=github&utm_content=agentgateway_link&utm_campaign=opik) |
| AIsuite | تسجيل آثار استدعاءات aisuite LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/aisuite?utm_source=opik&utm_medium=github&utm_content=aisuite_link&utm_campaign=opik) |
| Agno | تسجيل آثار استدعاءات إطار تنسيق الوكلاء Agno | [التوثيق](https://www.comet.com/docs/opik/integrations/agno?utm_source=opik&utm_medium=github&utm_content=agno_link&utm_campaign=opik) |
| Anthropic | تسجيل آثار استدعاءات Anthropic LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/anthropic?utm_source=opik&utm_medium=github&utm_content=anthropic_link&utm_campaign=opik) |
| Autogen | تسجيل آثار سير عمل الوكلاء في Autogen | [التوثيق](https://www.comet.com/docs/opik/integrations/autogen?utm_source=opik&utm_medium=github&utm_content=autogen_link&utm_campaign=opik) |
| Bedrock | تسجيل آثار استدعاءات Amazon Bedrock LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/bedrock?utm_source=opik&utm_medium=github&utm_content=bedrock_link&utm_campaign=opik) |
| BeeAI (Python) | تسجيل آثار استدعاءات إطار الوكلاء BeeAI Python | [التوثيق](https://www.comet.com/docs/opik/integrations/beeai?utm_source=opik&utm_medium=github&utm_content=beeai_link&utm_campaign=opik) |
| BeeAI (TypeScript) | تسجيل آثار استدعاءات إطار الوكلاء BeeAI TypeScript | [التوثيق](https://www.comet.com/docs/opik/integrations/beeai-typescript?utm_source=opik&utm_medium=github&utm_content=beeai_typescript_link&utm_campaign=opik) |
| BytePlus | تسجيل آثار استدعاءات BytePlus LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/byteplus?utm_source=opik&utm_medium=github&utm_content=byteplus_link&utm_campaign=opik) |
| Claude Code | مهارات Opik وخادم MCP عبر إضافة Opik | [GitHub](https://github.com/comet-ml/opik-mcp) |
| Cloudflare Workers AI | تسجيل آثار استدعاءات Cloudflare Workers AI | [التوثيق](https://www.comet.com/docs/opik/integrations/cloudflare-workers-ai?utm_source=opik&utm_medium=github&utm_content=cloudflare_workers_ai_link&utm_campaign=opik) |
| Cohere | تسجيل آثار استدعاءات Cohere LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/cohere?utm_source=opik&utm_medium=github&utm_content=cohere_link&utm_campaign=opik) |
| CrewAI | تسجيل آثار استدعاءات CrewAI | [التوثيق](https://www.comet.com/docs/opik/integrations/crewai?utm_source=opik&utm_medium=github&utm_content=crewai_link&utm_campaign=opik) |
| Cursor | تسجيل آثار محادثات Cursor | [التوثيق](https://www.comet.com/docs/opik/integrations/cursor?utm_source=opik&utm_medium=github&utm_content=cursor_link&utm_campaign=opik) |
| DeepSeek | تسجيل آثار استدعاءات DeepSeek LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/deepseek?utm_source=opik&utm_medium=github&utm_content=deepseek_link&utm_campaign=opik) |
| Dify | تسجيل آثار تشغيلات وكلاء Dify | [التوثيق](https://www.comet.com/docs/opik/integrations/dify?utm_source=opik&utm_medium=github&utm_content=dify_link&utm_campaign=opik) |
| DSPY | تسجيل آثار تشغيلات DSPy | [التوثيق](https://www.comet.com/docs/opik/integrations/dspy?utm_source=opik&utm_medium=github&utm_content=dspy_link&utm_campaign=opik) |
| Fireworks AI | تسجيل آثار استدعاءات Fireworks AI LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/fireworks-ai?utm_source=opik&utm_medium=github&utm_content=fireworks_ai_link&utm_campaign=opik) |
| Flowise AI | تسجيل آثار أداة Flowise AI المرئية لبناء تطبيقات LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/flowise?utm_source=opik&utm_medium=github&utm_content=flowise_link&utm_campaign=opik) |
| Gemini (Python) | تسجيل آثار استدعاءات Google Gemini LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/gemini?utm_source=opik&utm_medium=github&utm_content=gemini_link&utm_campaign=opik) |
| Gemini (TypeScript) | تسجيل آثار استدعاءات Google Gemini TypeScript SDK | [التوثيق](https://www.comet.com/docs/opik/integrations/gemini-typescript?utm_source=opik&utm_medium=github&utm_content=gemini_typescript_link&utm_campaign=opik) |
| Groq | تسجيل آثار استدعاءات Groq LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/groq?utm_source=opik&utm_medium=github&utm_content=groq_link&utm_campaign=opik) |
| Guardrails | تسجيل آثار عمليات التحقق في Guardrails AI | [التوثيق](https://www.comet.com/docs/opik/integrations/guardrails-ai?utm_source=opik&utm_medium=github&utm_content=guardrails_link&utm_campaign=opik) |
| Haystack | تسجيل آثار استدعاءات Haystack | [التوثيق](https://www.comet.com/docs/opik/integrations/haystack?utm_source=opik&utm_medium=github&utm_content=haystack_link&utm_campaign=opik) |
| Harbor | تسجيل آثار محاولات التقييم المعياري (benchmark) في Harbor | [التوثيق](https://www.comet.com/docs/opik/integrations/harbor?utm_source=opik&utm_medium=github&utm_content=harbor_link&utm_campaign=opik) |
| Instructor | تسجيل آثار استدعاءات LLM المنفّذة عبر Instructor | [التوثيق](https://www.comet.com/docs/opik/integrations/instructor?utm_source=opik&utm_medium=github&utm_content=instructor_link&utm_campaign=opik) |
| LangChain (Python) | تسجيل آثار استدعاءات LangChain LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/langchain?utm_source=opik&utm_medium=github&utm_content=langchain_link&utm_campaign=opik) |
| LangChain (JS/TS) | تسجيل آثار استدعاءات LangChain JavaScript/TypeScript | [التوثيق](https://www.comet.com/docs/opik/integrations/langchainjs?utm_source=opik&utm_medium=github&utm_content=langchainjs_link&utm_campaign=opik) |
| LangGraph | تسجيل آثار عمليات تنفيذ LangGraph | [التوثيق](https://www.comet.com/docs/opik/integrations/langgraph?utm_source=opik&utm_medium=github&utm_content=langgraph_link&utm_campaign=opik) |
| Langflow | تسجيل آثار أداة Langflow المرئية لبناء تطبيقات الذكاء الاصطناعي | [التوثيق](https://www.comet.com/docs/opik/integrations/langflow?utm_source=opik&utm_medium=github&utm_content=langflow_link&utm_campaign=opik) |
| LiteLLM | تسجيل آثار استدعاءات النماذج عبر LiteLLM | [التوثيق](https://www.comet.com/docs/opik/integrations/litellm?utm_source=opik&utm_medium=github&utm_content=litellm_link&utm_campaign=opik) |
| LiveKit Agents | تسجيل آثار استدعاءات إطار وكلاء الذكاء الاصطناعي LiveKit Agents | [التوثيق](https://www.comet.com/docs/opik/integrations/livekit?utm_source=opik&utm_medium=github&utm_content=livekit_link&utm_campaign=opik) |
| LlamaIndex | تسجيل آثار استدعاءات LlamaIndex LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/llama_index?utm_source=opik&utm_medium=github&utm_content=llama_index_link&utm_campaign=opik) |
| Mastra | تسجيل آثار استدعاءات إطار سير العمل للذكاء الاصطناعي Mastra | [التوثيق](https://www.comet.com/docs/opik/integrations/mastra?utm_source=opik&utm_medium=github&utm_content=mastra_link&utm_campaign=opik) |
| MCP Server (opik-mcp) | التحكم في Opik من Claude Code أو Cursor أو VS Code عبر Model Context Protocol | [التوثيق](https://www.comet.com/docs/opik/integrations/mcp-server?utm_source=opik&utm_medium=github&utm_content=mcp_server_link&utm_campaign=opik) |
| Microsoft Agent Framework (Python) | تسجيل آثار استدعاءات Microsoft Agent Framework | [التوثيق](https://www.comet.com/docs/opik/integrations/microsoft-agent-framework?utm_source=opik&utm_medium=github&utm_content=agent_framework_link&utm_campaign=opik) |
| Microsoft Agent Framework (.NET) | تسجيل آثار استدعاءات Microsoft Agent Framework .NET | [التوثيق](https://www.comet.com/docs/opik/integrations/microsoft-agent-framework-dotnet?utm_source=opik&utm_medium=github&utm_content=agent_framework_dotnet_link&utm_campaign=opik) |
| Mistral AI | تسجيل آثار استدعاءات Mistral AI LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/mistral?utm_source=opik&utm_medium=github&utm_content=mistral_link&utm_campaign=opik) |
| n8n | تسجيل آثار عمليات تنفيذ سير العمل في n8n | [التوثيق](https://www.comet.com/docs/opik/integrations/n8n?utm_source=opik&utm_medium=github&utm_content=n8n_link&utm_campaign=opik) |
| Novita AI | تسجيل آثار استدعاءات Novita AI LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/novita-ai?utm_source=opik&utm_medium=github&utm_content=novita_ai_link&utm_campaign=opik) |
| Ollama | تسجيل آثار استدعاءات Ollama LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/ollama?utm_source=opik&utm_medium=github&utm_content=ollama_link&utm_campaign=opik) |
| OpenAI (Python) | تسجيل آثار استدعاءات OpenAI LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/openai?utm_source=opik&utm_medium=github&utm_content=openai_link&utm_campaign=opik) |
| OpenAI (JS/TS) | تسجيل آثار استدعاءات OpenAI JavaScript/TypeScript | [التوثيق](https://www.comet.com/docs/opik/integrations/openai-typescript?utm_source=opik&utm_medium=github&utm_content=openai_typescript_link&utm_campaign=opik) |
| OpenAI Agents | تسجيل آثار استدعاءات OpenAI Agents SDK | [التوثيق](https://www.comet.com/docs/opik/integrations/openai_agents?utm_source=opik&utm_medium=github&utm_content=openai_agents_link&utm_campaign=opik) |
| OpenClaw | تسجيل آثار تشغيلات وكلاء OpenClaw | [التوثيق](https://www.comet.com/docs/opik/integrations/openclaw?utm_source=opik&utm_medium=github&utm_content=openclaw_link&utm_campaign=opik) |
| OpenRouter | تسجيل آثار استدعاءات OpenRouter LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/openrouter?utm_source=opik&utm_medium=github&utm_content=openrouter_link&utm_campaign=opik) |
| OpenTelemetry | تسجيل آثار الاستدعاءات المدعومة عبر OpenTelemetry | [التوثيق](https://www.comet.com/docs/opik/tracing/opentelemetry/overview?utm_source=opik&utm_medium=github&utm_content=opentelemetry_link&utm_campaign=opik) |
| OpenWebUI | تسجيل آثار محادثات OpenWebUI | [التوثيق](https://www.comet.com/docs/opik/integrations/openwebui?utm_source=opik&utm_medium=github&utm_content=openwebui_link&utm_campaign=opik) |
| Pipecat | تسجيل آثار استدعاءات الوكلاء الصوتيين الفوريين في Pipecat | [التوثيق](https://www.comet.com/docs/opik/integrations/pipecat?utm_source=opik&utm_medium=github&utm_content=pipecat_link&utm_campaign=opik) |
| Predibase | تسجيل آثار استدعاءات Predibase LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/predibase?utm_source=opik&utm_medium=github&utm_content=predibase_link&utm_campaign=opik) |
| Pydantic AI | تسجيل آثار استدعاءات وكلاء PydanticAI | [التوثيق](https://www.comet.com/docs/opik/integrations/pydantic-ai?utm_source=opik&utm_medium=github&utm_content=pydantic_ai_link&utm_campaign=opik) |
| Ragas | تسجيل آثار تقييمات Ragas | [التوثيق](https://www.comet.com/docs/opik/integrations/ragas?utm_source=opik&utm_medium=github&utm_content=ragas_link&utm_campaign=opik) |
| Semantic Kernel | تسجيل آثار استدعاءات Microsoft Semantic Kernel | [التوثيق](https://www.comet.com/docs/opik/integrations/semantic-kernel?utm_source=opik&utm_medium=github&utm_content=semantic_kernel_link&utm_campaign=opik) |
| Smolagents | تسجيل آثار وكلاء Smolagents | [التوثيق](https://www.comet.com/docs/opik/integrations/smolagents?utm_source=opik&utm_medium=github&utm_content=smolagents_link&utm_campaign=opik) |
| Spring AI | تسجيل آثار استدعاءات إطار Spring AI | [التوثيق](https://www.comet.com/docs/opik/integrations/spring-ai?utm_source=opik&utm_medium=github&utm_content=spring_ai_link&utm_campaign=opik) |
| Strands Agents | تسجيل آثار استدعاءات وكلاء Strands | [التوثيق](https://www.comet.com/docs/opik/integrations/strands-agents?utm_source=opik&utm_medium=github&utm_content=strands_agents_link&utm_campaign=opik) |
| Together AI | تسجيل آثار استدعاءات Together AI LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/together-ai?utm_source=opik&utm_medium=github&utm_content=together_ai_link&utm_campaign=opik) |
| TrueFoundry | تسجيل آثار استدعاءات TrueFoundry AI Gateway LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/truefoundry?utm_source=opik&utm_medium=github&utm_content=truefoundry_link&utm_campaign=opik) |
| TypeSafe AI | تسجيل آثار استدعاءات TypeSafe AI (Jev) System One | [التوثيق](https://www.comet.com/docs/opik/integrations/typesafe?utm_source=opik&utm_medium=github&utm_content=typesafe_link&utm_campaign=opik) |
| Vercel AI SDK | تسجيل آثار استدعاءات Vercel AI SDK | [التوثيق](https://www.comet.com/docs/opik/integrations/vercel-ai-sdk?utm_source=opik&utm_medium=github&utm_content=vercel_ai_sdk_link&utm_campaign=opik) |
| VoltAgent | تسجيل آثار استدعاءات إطار الوكلاء VoltAgent | [التوثيق](https://www.comet.com/docs/opik/integrations/voltagent?utm_source=opik&utm_medium=github&utm_content=voltagent_link&utm_campaign=opik) |
| WatsonX | تسجيل آثار استدعاءات IBM watsonx LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/watsonx?utm_source=opik&utm_medium=github&utm_content=watsonx_link&utm_campaign=opik) |
| xAI Grok | تسجيل آثار استدعاءات xAI Grok LLM | [التوثيق](https://www.comet.com/docs/opik/integrations/xai-grok?utm_source=opik&utm_medium=github&utm_content=xai_grok_link&utm_campaign=opik) |

> [!TIP]
> إذا لم يكن إطار العمل الذي تستخدمه مدرجًا أعلاه، فلا تتردّد في [فتح بلاغ (issue)](https://github.com/comet-ml/opik/issues) أو إرسال طلب دمج (PR) يضيف التكامل.

إذا كنت لا تستخدم أيًا من أُطر العمل السابقة، فيمكنك أيضًا استخدام المزخرف `track` من أجل [تسجيل الآثار](https://www.comet.com/docs/opik/tracing/advanced/log_traces/?from=llm&utm_source=opik&utm_medium=github&utm_content=traces_link&utm_campaign=opik):

```python
import opik

opik.configure(use_local=True) # التشغيل محليًا

@opik.track
def my_llm_function(user_question: str) -> str:
    # ضع شيفرة LLM الخاصة بك هنا

    return "Hello"
```

> [!TIP]
> يمكن استخدام المزخرف track مع أي من تكاملاتنا، كما يمكن استخدامه لتتبّع استدعاءات الدوال المتداخلة.

<a id="-llm-as-a-judge-metrics"></a>

### 🧑‍⚖️ مقاييس LLM بدور الحَكَم (LLM as a Judge)

تتضمن حزمة Opik لـ Python عددًا من مقاييس LLM as a judge لمساعدتك على تقييم تطبيق LLM الخاص بك. اعرف المزيد في [توثيق المقاييس](https://www.comet.com/docs/opik/evaluation/metrics/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=metrics_2_link&utm_campaign=opik).

تستدعي هذه المقاييس نموذج LLM عبر مكتبة LiteLLM، وهي اعتمادية (dependency) اختيارية لحزمة SDK، لذا ثبّتها أولًا:

```bash
pip install "opik[evaluation]"
```

ثم استورد المقياس المناسب واستخدم الدالة `score`:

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

تتضمن Opik أيضًا عددًا من المقاييس الاستدلالية (heuristic) الجاهزة، وتتيح لك إنشاء مقاييسك الخاصة. اعرف المزيد في [توثيق المقاييس](https://www.comet.com/docs/opik/evaluation/metrics/overview?from=llm&utm_source=opik&utm_medium=github&utm_content=metrics_3_link&utm_campaign=opik).

<a id="-evaluating-your-llm-application"></a>

### 🔍 تقييم تطبيقات LLM الخاصة بك

تتيح لك Opik تقييم تطبيق LLM أثناء التطوير عبر [مجموعات البيانات](https://www.comet.com/docs/opik/evaluation/advanced/manage_datasets/?from=llm&utm_source=opik&utm_medium=github&utm_content=datasets_2_link&utm_campaign=opik) و[التجارب](https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm/?from=llm&utm_source=opik&utm_medium=github&utm_content=experiments_link&utm_campaign=opik). وتوفّر لوحة معلومات Opik رسومًا بيانية محسّنة للتجارب وتعاملًا أفضل مع الآثار الكبيرة. ويمكنك أيضًا تشغيل التقييمات ضمن مسار CI/CD لديك باستخدام [تكامل PyTest](https://www.comet.com/docs/opik/evaluation/overview/?from=llm&utm_source=opik&utm_medium=github&utm_content=pytest_2_link&utm_campaign=opik).

<a id="-star-us-on-github"></a>

## ⭐ ادعمنا بنجمة على GitHub

إذا وجدت Opik مفيدة، فنرجو أن تمنحنا نجمة! دعمك يساعدنا على تنمية مجتمعنا ومواصلة تحسين المنتج.

<a href="https://github.com/comet-ml/opik">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://cdn.comet.com/opik/star-history/star-history-dark.svg" />
    <img alt="Star History Chart" src="https://cdn.comet.com/opik/star-history/star-history-light.svg" />
  </picture>
</a>

<a id="-contributing"></a>

## 🤝 المساهمة

هناك طرق كثيرة للمساهمة في Opik:

- إرسال [بلاغات الأخطاء](https://github.com/comet-ml/opik/issues) و[طلبات الميزات](https://github.com/comet-ml/opik/issues)
- مراجعة التوثيق وإرسال [طلبات الدمج (Pull Requests)](https://github.com/comet-ml/opik/pulls) لتحسينه
- التحدّث أو الكتابة عن Opik و[إخبارنا بذلك](https://chat.comet.com)
- التصويت على [طلبات الميزات الشائعة](https://github.com/comet-ml/opik/issues?q=is%3Aissue+is%3Aopen+label%3A%22enhancement%22) لإظهار دعمك

لمعرفة المزيد عن طريقة المساهمة في Opik، راجع [إرشادات المساهمة](CONTRIBUTING.md).
