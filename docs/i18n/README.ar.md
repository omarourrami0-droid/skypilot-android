<div dir="rtl">

<p align="center" dir="ltr">
  <a href="../../README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <a href="README.es.md">Español</a> · <a href="README.fr.md">Français</a> · <b>العربية</b>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../../assets/skypilot-banner-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="../../assets/skypilot-banner-light.svg" />
    <img alt="SkyPilot — وكيل ذكاء اصطناعي مفتوح المصدر لأندرويد" src="../../assets/skypilot-banner-dark.svg" width="100%" />
  </picture>
</p>

# SkyPilot v3.5 — وكيل ذكاء اصطناعي مفتوح المصدر للتحكم الكامل بهاتف أندرويد

**SkyPilot** هو وكيل ذكاء اصطناعي صوتي وبصري مفتوح المصدر يعمل **محلياً 100% على هاتفك الأندرويد** — دون حاسوب، ودون كابل USB، ودون خوادم وسيطة. يدعم **Gemini Live** و**OpenAI Realtime** و**Claude Vision** و**OpenRouter** وخوادم **Ollama / vLLM** المحلية، وينفّذ 39 أداة موثّقة بحماية أمنية مفروضة في الكود.

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4">
    <img src="../../assets/skypilot-demo.gif" alt="عرض SkyPilot v3.5" width="88%" />
  </a>
  <br />
  <sub>
    <a href="https://omarourrami0-droid.github.io/skypilot-android/"><b>الموقع الرسمي</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5.0-android.apk"><b>تحميل APK v3.5.0</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Explainer-Full.mp4"><b>مشاهدة الفيديو الشارح الكامل (1:51)</b></a>
  </sub>
</p>

## أبرز المزايا

- **تبديل فوري بين جميع المزوّدين (سحابي أو محلي 100%):** `Gemini Live`، `OpenAI Realtime`، `Claude Vision`، `OpenRouter`، وخوادم `Ollama / vLLM` المحلية.
- **حصن أمني برمجي (56/56 اختبار أمان ناجح · 0 تنبيهات CodeQL):** تشفير عتادي `StrongBox TEE`، تتبّع التلوث ضد حقن الأوامر غير المباشر، صدّ الأزرار المموّهة، درع الخصوصية متعدد النوافذ لتطبيقات البنوك والمصادقة الثنائية، وتأكيد بالضغط الفعلي لثانية واحدة.
- **أوامر محلية فورية (`0ms`) وكلمة إيقاف صوتية:** تشغيل الفلاش والواي فاي والصوت والإيقاف الطارئ محلياً دون انتظار السحابة.
- **دعم جميع أنواع أقفال الشاشة:** السحب ورمز PIN وكلمة المرور ونمط `3×3` محمية بالبصمة مع قفل تلقائي بعد محاولتين فاشلتين.
- **توافق واسع مع أندرويد 11–15+:** يعمل عبر خدمة إمكانية الوصول مباشرةً (مع دعم اختياري لـ `Shizuku` بسرعة `<25ms`) ودليل توافق مدمج لأجهزة Samsung وXiaomi وOPPO وVivo وHuawei وPixel.

## التشغيل السريع

1. حمّل ملف `SkyPilot-v3.5.0-android.apk` من [صفحة الإصدارات](https://github.com/omarourrami0-droid/skypilot-android/releases) وتحقق من بصمته عبر `SHA256SUMS.txt`.
2. افتح **SkyPilot ← الإعدادات**، واختر مزوّد الذكاء الاصطناعي وأدخل مفتاحك أو رابط خادم Ollama المحلي.
3. فعّل **خدمة إمكانية الوصول** والميكروفون، ثم انقر على الكرة الرئيسية وابدأ التحدث.

---
مفتوح المصدر برخصة [MIT](../../LICENSE) · التوثيق الإنجليزي الكامل في [README.md](../../README.md) · نموذج التهديدات الأمني في [SECURITY.md](../../SECURITY.md).

</div>
