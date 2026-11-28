package com.filmko.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.horizontalScroll
import kotlinx.coroutines.tasks.await
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.MediaController
import android.widget.VideoView
import java.io.File

// =====================================================================
//  مركز الشرح: خطوات بالعربي + رسم توضيحي بسيط (بيترسم بالكود، من غير ملفات صور)
//  والصوت والفيديو بيتحمّلوا عند الطلب من روابط إنت بتحطها في Firestore:
//  config/guide = { items: [ { section: "عنوان القسم", title: "...", url: "https://...", kind: "video" | "audio" | "image" } ] }
//  مفيش وسائط مدمجة في التطبيق عشان يفضل خفيف
// =====================================================================
object GuideData {
    class Sec(val title: String, val links: List<Pair<String, String>>, val steps: List<String>)

    /** أزرار نسخ سريعة لكل قسم: (اسم الزر, القيمة). القيمة "asset:اسم" معناها محتوى ملف من التطبيق */
    val copies: Map<String, List<Pair<String, String>>> = mapOf(
        "إنشاء حساب GitHub" to listOf("نسخ: repo" to "repo", "نسخ: workflow" to "workflow"),
        "إنشاء حساب GitLab (اختياري)" to listOf("نسخ اسم المشروع" to "filmko-backup", "نسخ اسم السر GITLAB_PROJECT" to "GITLAB_PROJECT", "نسخ اسم السر GITLAB_TOKEN" to "GITLAB_TOKEN"),
        "إنشاء مشروع Firebase" to listOf("نسخ اسم الحزمة" to "com.filmko.app", "نسخ إيميل الأدمن" to "admin@filmko.app", "نسخ قواعد Firestore" to "asset:firestore.rules"),
        "النسخ الاحتياطي" to listOf("نسخ اسم السر FIREBASE_SERVICE_ACCOUNT" to "FIREBASE_SERVICE_ACCOUNT", "نسخ اسم السر BACKUP_PASSPHRASE" to "BACKUP_PASSPHRASE", "نسخ اسم السر ALT_FIREBASE_SERVICE_ACCOUNT" to "ALT_FIREBASE_SERVICE_ACCOUNT"),
        "مرآة ملفات الفيديو (حساب GitHub تاني)" to listOf("نسخ اسم المستودع المقترح" to "filmko-mirror", "نسخ اسم السر MIRROR_REPOS" to "MIRROR_REPOS"),
        "نشر قواعد Firestore تلقائيًا" to listOf("نسخ قواعد Firestore" to "asset:firestore.rules", "نسخ اسم السر FIREBASE_SERVICE_ACCOUNT" to "FIREBASE_SERVICE_ACCOUNT"),
        "مرايا الفيديو: S3 / WebDAV / سيرفرك" to listOf("نسخ اسم السر CUSTOM_ENDPOINTS" to "CUSTOM_ENDPOINTS", "نسخ شكل السطر" to "https://upload.example.com/path|TOKEN-OR-USER:PASS|https://cdn.example.com/path"),
        "الخصوصية وسجل الأجهزة" to listOf("نسخ مسار الخصوصية" to "الرئيسية ← الخصوصية وإحصاءات الاستخدام"),
        "التحويل التلقائي لقاعدة Firebase" to listOf("نسخ اسم السر ALT_FIREBASE_SERVICE_ACCOUNT" to "ALT_FIREBASE_SERVICE_ACCOUNT"),
        "حالة الربط وتفعيل التشفير ورابط QR" to listOf("نسخ اسم السر siteUrl" to "siteUrl", "فتح إنشاء توكن" to "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko"),
        "الدومينات (سلسلة عناوين تملكها)" to listOf("نسخ اسم السجل CNAME" to "CNAME", "نسخ سجل مثال: www" to "www"),
        "تغيير قاعدة البيانات" to listOf("نسخ قواعد Firestore" to "asset:firestore.rules", "نسخ إيميل الأدمن" to "admin@filmko.app"),
        "البداية والتثبيت" to listOf("نسخ إيميل الأدمن" to "admin@filmko.app")
    )

    val extraLinks: Map<String, List<Pair<String, String>>> = mapOf(
        "إنشاء حساب GitHub" to listOf("إنشاء توكن جديد (classic)" to "https://github.com/settings/tokens/new"),
        "إنشاء مشروع Firebase" to listOf("فتح Firebase Console لإضافة مشروع" to "https://console.firebase.google.com/"),
        "إنشاء حساب GitLab (اختياري)" to listOf("مشروع جديد" to "https://gitlab.com/projects/new")
    )

    val sections = listOf(
        Sec("البداية والتثبيت", emptyList(), listOf(
            "امسح النسخة القديمة لو التوقيع مختلف (لو ظهر «تعارض مع تطبيق موجود»).",
            "ثبّت ملف APK واسمح بالتثبيت من مصادر غير معروفة.",
            "افتح الإدارة بالرقم السري.",
            "من تبويب «قاعدة البيانات» اضبط كلمة سر الطوارئ المحلية.",
            "من النسخ الاحتياطي اضبط كلمة سر التشفير وأضف مكان حفظ.")),
        Sec("إنشاء حساب GitHub", listOf("فتح صفحة التسجيل" to "https://github.com/signup", "صفحة التوكنات" to "https://github.com/settings/tokens"), listOf(
            "افتح صفحة التسجيل وأنشئ حسابك بنفسك بإيميلك (التحقق والكابتشا بتعملهم إنت).",
            "فعّل التحقق بخطوتين من إعدادات الأمان.",
            "اضغط زر «توكن GitHub» في التطبيق: بيفتح صفحة Generate new token (classic) وصلاحيتي repo و workflow متعلّمين مسبقًا.",
            "لو الصفحة ما اتفتحتش بالصلاحيات: من GitHub اضغط صورتك فوق يمين ثم Settings ثم في آخر القائمة اليسار Developer settings ثم Personal access tokens ثم Tokens (classic) ثم Generate new token (classic).",
            "في خانة Note اكتب filmko. في Expiration اختار مدة (مثلًا 90 يوم). علّم المربعين repo و workflow.",
            "انزل لآخر الصفحة واضغط الزر الأخضر Generate token.",
            "انسخ التوكن مرة واحدة والصقه في خانة التوكن في التطبيق فقط. ماتبعتوش لأي حد.",
            "اضغط «تحقق من التوكن» ثم «إنشاء وربط».")),
        Sec("إنشاء حساب GitLab (اختياري)", listOf("فتح صفحة التسجيل" to "https://gitlab.com/users/sign_up"), listOf(
            "افتح صفحة التسجيل وأنشئ حسابك بنفسك.",
            "أنشئ مشروع خاص (Private) باسم filmko-backup.",
            "من إعدادات الحساب اعمل Personal access token بصلاحية api.",
            "حط اسم المشروع والتوكن في أسرار مستودع GitHub: GITLAB_PROJECT وGITLAB_TOKEN.")),
        Sec("إنشاء مشروع Firebase", listOf("فتح Firebase Console" to "https://console.firebase.google.com/"), listOf(
            "ادخل بحساب Google بتاعك (أو أنشئ واحد بنفسك).",
            "اضغط Create a project (أو Add project). اكتب اسم المشروع واضغط Continue. ممكن توقف Google Analytics ثم Create project وانتظر Continue.",
            "Build ثم Firestore Database ثم Create database.",
            "Build ثم Authentication ثم Sign-in method: فعّل Anonymous وEmail/Password.",
            "Add app (أندرويد) باسم الحزمة com.filmko.app ونزّل google-services.json.",
            "أنشئ مستخدم الأدمن admin@filmko.app في Authentication.",
            "في Firestore Rules الصق محتوى firestore.rules واضغط Publish.",
            "للنسخ السحابي: اضغط أيقونة الترس جنب Project Overview ثم Project settings ثم تبويب Service accounts ثم زر Generate new private key ثم Generate key. هيتنزل ملف JSON: افتحه بأي محرر نصوص وانسخ كل محتواه والصقه في خانة «محتوى ملف حساب الخدمة» في التطبيق، ولا تبعته لأي حد.")),
        Sec("تغيير قاعدة البيانات", emptyList(), listOf(
            "الإدارة ثم قاعدة البيانات.",
            "الصق محتوى google-services.json الجديد.",
            "اضغط اختبار، لازم ينجح.",
            "اضغط تفعيل: التطبيق يعيد التشغيل على القاعدة الجديدة.",
            "ارجع للنسخ الاحتياطي واستعد آخر نسخة.")),
        Sec("النسخ الاحتياطي", emptyList(), listOf(
            "حط كلمة سر التشفير (٨ حروف أو أكتر) واكتبها في مكان آمن.",
            "أضف مكان حفظ: توكن GitHub ثم «إنشاء وربط».",
            "أضف الأسرار في المستودع: FIREBASE_SERVICE_ACCOUNT وBACKUP_PASSPHRASE.",
            "من Actions شغّل Filmko cloud backup يدويًا للتجربة.",
            "كل مكان جديد تضيفه بيتجهز بنفس الملفات، وبيتنسخ له آخر نسخة من الأماكن التانية.",
            "النسخ الكبيرة بتتقسم لأجزاء تلقائيًا والاستعادة بتجمعها.")),
        Sec("مرآة ملفات الفيديو (حساب GitHub تاني)", listOf("فتح التسجيل (حساب تاني)" to "https://github.com/signup", "إنشاء مستودع جديد" to "https://github.com/new", "إنشاء توكن" to "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko-mirror"), listOf(
            "لازم حساب GitHub تاني مختلف عن الأساسي (بإيميل تاني) عشان لو الأول اتقفل تفضل نسخة.",
            "في الحساب التاني اضغط «إنشاء مستودع جديد»، الاسم مثلًا filmko-mirror، واختار Private ثم Create repository.",
            "اضغط «إنشاء توكن» وسجّل دخول بالحساب التاني، واضغط Generate token وانسخه.",
            "في التطبيق: النسخ الاحتياطي ثم قسم 4 «مرآة ملفات الفيديو»: اكتب owner/repo للحساب التاني والصق التوكن واضغط «ضبط مرآة الفيديو».",
            "لازم تشوف رسالة ✓. من بعدها كل فيديو جديد بيتشفّر ويترفع للمستودعين تلقائيًا، والتطبيق يبدّل للتاني لو الأول وقع.",
            "الفيديوهات القديمة مش بتتنسخ بأثر رجعي.")),
        Sec("مرايا الفيديو: S3 / WebDAV / سيرفرك", listOf("Cloudflare R2" to "https://dash.cloudflare.com/?to=/:account/r2/overview", "Backblaze B2" to "https://secure.backblaze.com/b2_buckets.htm"), listOf(
            "ده كله على سيرفرات إنت مالكها أو حساب بتفتحه بنفسك. مفيش مواقع رفع مجهولة.",
            "S3 (R2 أو B2): اعمل bucket خاص، وفعّل رابط عام للقراءة (أو دومين مربوط بيه).",
            "اعمل Access key بصلاحية قراءة وكتابة على الـ bucket ده بس، وخد الـ endpoint (https://...).",
            "في التطبيق: النسخ الاحتياطي ثم «مخزن كائنات»: الصق الخمس قيم في الحقول واضغط «ضبط مخزن الكائنات».",
            "WebDAV أو أي سيرفر يقبل HTTP PUT: اكتب سطر https://عنوان-الرفع|توكن أو user:password|https://الرابط-العام واضغط «ضبط النقاط المخصصة». لازم https.",
            "كل فيديو جديد بيتشفّر ويترفع لكل النقاط، والمشغّل بيجرّب بعضها لو الأول وقع. لنسخ القديم اضغط «نسخ الفيديوهات القديمة» ثم «تحديث روابط المرايا في التطبيق».",
            "المفاتيح بتتخزن كأسرار مشفّرة على GitHub ومش بتظهر تاني.")),
        Sec("نشر قواعد Firestore تلقائيًا", emptyList(), listOf(
            "لازم تكون ضفت FIREBASE_SERVICE_ACCOUNT من قسم ضبط الأسرار في النسخ الاحتياطي.",
            "النسخ الاحتياطي ثم «معاينة القواعد اللي هتتنشر» وراجعها.",
            "اضغط «نشر القواعد»، استنى حوالي دقيقة، واضغط «تحقق من النشر».",
            "✓ معناها إن القواعد المنشورة مطابقة للملف (وعلى القاعدة البديلة كمان لو مضبوطة).",
            "لو ظهر ✗ فيه سبب: غالبًا حساب الخدمة ناقصه صلاحية Firebase Rules.")),
        Sec("الإعلانات والإحصاءات", emptyList(), listOf(
            "الإدارة ثم الإعلانات: اكتب رابط الإعلان وفعّل التبديل.",
            "«بوابة إعلان قبل التشغيل والتحميل»: شاشة ظاهرة المستخدم يقفلها بنفسه بزر الإغلاق، وبعدها يتفتح التشغيل أو التحميل.",
            "الفاصل بالثواني بين بوابتين بيتضبط من الحقل اللي تحتها.",
            "أول تشغيل بتظهر نافذة إفصاح عن اللي بيتسجل (موافق / لا). الإدارة ثم الأجهزة ثم «سجل» جنب الجهاز بيعرض الأحداث بما فيها أحداث الإعلانات.",
            "لو جهاز ما ظهرش من مدة بيتعرض «غير نشط»: التطبيق مش بيقدر يعرف الحذف مباشرة.")),
        Sec("الدومينات (سلسلة عناوين تملكها)", listOf("GitHub Pages: الدليل الرسمي" to "https://docs.github.com/pages/configuring-a-custom-domain-for-your-github-pages-site", "إنشاء توكن" to "https://github.com/settings/tokens/new?scopes=repo,workflow&description=filmko-domains"), listOf(
            "الدومين لازم تكون إنت مالكه (من أي شركة تسجيل دومينات بتشتري منها بحسابك). مفيش دومينات مجانية مجهولة.",
            "في لوحة تحكم شركة الدومين افتح إعدادات DNS للدومين.",
            "أضف سجل CNAME: الاسم (مثلًا www) والقيمة owner.github.io (اسم حسابك على GitHub بدل owner). التطبيق بيعرضلك السطر الجاهز بعد إضافة الدومين.",
            "في التطبيق: الإدارة ثم الدومينات: اكتب الدومين الجديد واضغط إضافة (محتاج توكن GitHub بصلاحية repo).",
            "التطبيق بيرفع صفحة التحميل للدومين الجديد، وبيحدّث قائمة الدومينات في كل الصفحات تلقائيًا (refreshAll) فكل دومين بيعرف التانيين، والصفحة بتجرّب التاني لو الأول وقع.",
            "دومين جديد بيدخل السلسلة بنفس الطريقة، ولو دومين اتقفل شيله من القائمة والباقي بيكمل.",
            "الدومين ممكن ياخد من دقايق لساعات عشان الـ DNS ينتشر وشهادة HTTPS تتفعل: ده من عند الشركة وGitHub، مش من التطبيق.")),
        Sec("الخصوصية وسجل الأجهزة", emptyList(), listOf(
            "أول تشغيل بيظهر إشعار سفلي غير حاجب بيشرح اللي بيتسجل، ويختفي لوحده بعد ثواني.",
            "التجميع بيفضل متوقف لحد ما المستخدم يضغط «موافق». لو الإشعار اختفى من غير قرار، يفضل متوقف.",
            "القرار ممكن يتغيّر في أي وقت: الشاشة الرئيسية ثم «الخصوصية وإحصاءات الاستخدام» (فيه الشرح الكامل والتبديل).",
            "اللي بيتسجل: رقم تثبيت عشوائي، إصدار التطبيق، موديل الجهاز وإصدار أندرويد، الفتح والشاشات، المشاهدة والتحميل والبحث والأخطاء وأحداث الإعلانات، وآخر ظهور.",
            "للإدارة: الإدارة ثم الأجهزة ثم «سجل» جنب الجهاز. الجهاز اللي يغيب فترة بيظهر «غير نشط من تاريخ كذا» والحذف الفعلي مش بيتعرف مباشرة.",
            "الإرسال مجمّع (كل ساعات)، مش لحظي، عشان التطبيق يفضل خفيف.")),
        Sec("التحويل التلقائي لقاعدة Firebase", emptyList(), listOf(
            "ضيف قاعدة بديلة: الإدارة ثم قاعدة البيانات ثم أضف بديلة (الصق google-services.json الجديد واضغط اختبار).",
            "النسخ السحابي بيملّي القاعدة البديلة (بيانات وإعدادات ومفاتيح) لو ضفت سر ALT_FIREBASE_SERVICE_ACCOUNT، والقواعد بتتنشر عليها كمان.",
            "التطبيق بيفحص القاعدة الحالية بعد حوالي 20 ثانية من التشغيل، وبحد أقصى مرة كل 30 دقيقة.",
            "لو القاعدة مش بترد والنت شغال، بيجرّب البدائل ويفعّل أول واحدة سليمة ويعيد التشغيل مرة.",
            "ده لسه ما اتجرّبش على قاعدة واقعة. لو ما كانش فيه بدائل أو النت مقطوع، مفيش تحويل.")),
        Sec("الأداء وسرعة التطبيق", emptyList(), listOf(
            "القوائم في الشاشة الرئيسية كسولة (بتحمّل اللي على الشاشة بس) وكل عنصر له مفتاح ثابت.",
            "الصور بتتخزن في كاش على الجهاز. الجهاز القوي بياخد نفس جودة الصور الكاملة، والوضع الخفيف بيتفعّل تلقائيًا بس على الجهاز الضعيف أو النت البطيء، أو من «توفير البيانات».",
            "الأعمال غير الأساسية (فحص التحويل التلقائي، حالة النسخ، الإحصاءات) بتتأجل بعد ظهور الشاشة، ومفيش شغل إضافي أثناء التشغيل.",
            "لو لقيت بطء: جرّب «توفير البيانات»، وقفل التطبيقات التقيلة، وابعت الجهاز والإصدار للدعم.")),
        Sec("حالة الربط وتفعيل التشفير ورابط QR", emptyList(), listOf(
            "الإدارة ثم المحتوى ثم QR: بطاقة «أدوات الربط الحالية» بتتحدّث كل 3 ثواني.",
            "حساب GitHub والتوكن: بيظهر «مربوط ✓» بعد ما التطبيق يسأل GitHub فعلًا ويقبل التوكن، وبيعرض اسم الحساب. «غير مربوط» لو مفيش توكن، و«التوكن مش شغال» لو GitHub رفضه.",
            "لو مربوط بحساب مش حسابك: اضغط «إلغاء ربط GitHub» (بيمسح التوكن من التطبيق). ولو التوكن مش بتاعك، اعمل له Revoke من GitHub: Settings ثم Developer settings ثم Personal access tokens.",
            "تفعيل التشفير: اضغط «تفعيل تشفير الفيديو» في نفس البطاقة (بيظهر لما التوكن يكون ✓). محتاج توكن فيه repo و workflow.",
            "رابط QR الأساسي والجديد: بيعتمدوا على عنوان الموقع siteUrl بس. اكتبه من الإعدادات أو ضيف دومين من قسم الدومينات. مفيش علاقة بالتوكن.",
            "مكان نسخ احتياطي بديل: الإدارة ثم النسخ الاحتياطي ثم «إضافة مكان» (حساب GitHub أو GitLab تاني). وقاعدة Firebase بديلة: الإدارة ثم قاعدة البيانات.")),
        Sec("صفحة التحميل (QR)", emptyList(), listOf(
            "حط عنوان موقعك في إعدادات التطبيق (siteUrl).",
            "ارفع filmko.apk على نفس الموقع أو حط رابطه في apkUrl.",
            "الـ QR بيفتح الصفحة، والصفحة بتفتح التطبيق أو بتنزّله.")),
        Sec("لو حاجة وقعت", emptyList(), listOf(
            "الأدمن مش بيفتح: زر «طوارئ» في شاشة الدخول.",
            "فايربيز وقع: أنشئ مشروع جديد وفعّله من قاعدة البيانات.",
            "حساب GitHub اتقفل: استعد من مكان تاني من النسخ الاحتياطي."))
    )
}

@Composable
fun GuideCenterTab() {
    val ctx = LocalContext.current
    var sel by remember { mutableIntStateOf(0) }
    var media by remember { mutableStateOf<List<Map<String, Any?>>>(emptyList()) }
    LaunchedEffect(Unit) {
        try {
            val d = Repo.db.collection("config").document("guide").get().await()
            @Suppress("UNCHECKED_CAST")
            media = (d.get("items") as? List<Map<String, Any?>>).orEmpty()
        } catch (_: Exception) { }
    }
    val s = GuideData.sections[sel]
    var playing by remember { mutableStateOf<File?>(null) }
    playing?.let { f ->
        AlertDialog(onDismissRequest = { playing = null }, confirmButton = { TextButton(onClick = { playing = null }) { Text("إغلاق") } },
            text = {
                AndroidView(modifier = Modifier.fillMaxWidth().height(240.dp), factory = { c ->
                    VideoView(c).apply {
                        setMediaController(MediaController(c).also { it.setAnchorView(this) })
                        setVideoPath(f.absolutePath); setOnPreparedListener { it.start() }
                    }
                })
            })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("مركز الشرح", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GuideData.sections.forEachIndexed { i, x -> FilterChip(selected = sel == i, onClick = { sel = i }, label = { Text(x.title) }) }
        }
        // رسم توضيحي: خطوات متوصلة
        val n = s.steps.size
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val gap = size.width / (n + 1)
            for (i in 0 until n) {
                val cx = gap * (i + 1)
                if (i > 0) drawLine(Color(0xFF888888), Offset(cx - gap + 10f, size.height / 2), Offset(cx - 10f, size.height / 2), 3f)
                drawCircle(Color(0xFFE50914), 9f, Offset(cx, size.height / 2))
            }
        }
        OutlinedButton(onClick = {
            try {
                val f = File(ctx.cacheDir, "guide_s${sel + 1}.mp4")
                if (!f.exists()) ctx.assets.open("guide/s${sel + 1}.mp4").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                playing = f
            } catch (_: Exception) { }
        }) { Text("▶ شاهد الشرح (فيديو بصوت)") }
        s.steps.forEachIndexed { i, t -> Text("${i + 1}. $t", fontSize = 14.sp) }
        GuideData.copies[s.title].orEmpty().forEach { (label, v) ->
            OutlinedButton(onClick = {
                val text = if (v.startsWith("asset:")) try { ctx.assets.open(v.removePrefix("asset:")).bufferedReader().use { it.readText() } } catch (_: Exception) { "" } else v
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("filmko", text))
                android.widget.Toast.makeText(ctx, "اتنسخ", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("📋 $label") }
        }
        (s.links + GuideData.extraLinks[s.title].orEmpty()).forEach { (label, url) ->
            OutlinedButton(onClick = { try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { } }) { Text(label) }
        }
        val mine = media.filter { it["section"]?.toString() == s.title }
        if (mine.isNotEmpty()) {
            Text("وسائط الشرح (بتتحمّل عند الضغط)", fontWeight = FontWeight.Bold)
            mine.forEach { m ->
                val kind = when (m["kind"]?.toString()) { "video" -> "🎬 "; "audio" -> "🔊 "; else -> "🖼 " }
                val url = m["url"]?.toString().orEmpty()
                OutlinedButton(enabled = url.startsWith("https://"), onClick = { try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { } }) { Text(kind + m["title"]?.toString().orEmpty()) }
            }
        }
    }
}
