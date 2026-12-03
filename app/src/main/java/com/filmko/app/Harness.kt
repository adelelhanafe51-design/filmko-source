package com.filmko.app

import org.json.JSONObject

/**
 * عميل Harness — بالأشكال اللي اتأكدت على حساب تجريبي (عقد الـAPI):
 *  - التوكن Personal Access Token في هيدر x-api-key.
 *  - خط أنابيب واحد بيتعمل مرة لكل توكن، وبعد كده بيتعاد استخدامه.
 *  - كل تنفيذ = شريحة واحدة (مش فيلم كامل)، عشان كل خانة فاضية على كل الحسابات تتشغل.
 *  - ffmpeg بيتقفل على الرابط مباشرة بـ -ss و -t (مفيش تنزيل للفيلم كله على الماكينة).
 *  - إعدادات الـGOP ثابتة زي العقد بالحرف عشان الشرائح تتلزق من غير إعادة ترميز.
 *  - Harness مش بيحفظ ملفات على الخطة المجانية، فمكان الرفع بيتبعت كمدخل (UPLOAD_URL) مع هيدر اختياري.
 * التوكن ومعلومات الحساب بتتقرا من مستند الأسرار المختوم (Machines)، ومابتتطبعش ومابتظهرش في الشاشة.
 */
object Harness {
    private const val BASE = "https://app.harness.io/gateway/pipeline/api"
    const val PIPE_ID = "filmko_seg"
    const val SECRET_NAME = "gh_token"

    class Ctx(val token: String, val acct: String, val org: String, val proj: String, val pipe: String)

    private fun q(c: Ctx) =
        "accountIdentifier=${c.acct}&orgIdentifier=${c.org}&projectIdentifier=${c.proj}"

    private fun hdr(t: String, ct: String = "application/json") =
        mapOf("x-api-key" to t, "Content-Type" to ct, "Accept" to "application/json")

    /** إعدادات الترميز: نفس العقد بالحرف. LADDER = الجودات المطلوبة بالترتيب */
    private fun command(ladder: String): String {
        // الرفع على إصدار GitHub المؤقت part-<VID> بواجهة رفع الإصدارات (مفيش PUT عادي على إصدارات GitHub).
        // التوكن سرّ Harness اسمه gh_token، مش مدخل عادي، عشان مايظهرش في سجل التنفيذ.
        val tok = "<+secrets.getValue(" + '"' + "gh_token" + '"' + ")>"
        val sb = StringBuilder()
        sb.append("set -e\n")
        sb.append("apt-get update -qq >/dev/null 2>&1 || true\n")
        sb.append("apt-get install -y -qq ffmpeg curl >/dev/null 2>&1 || true\n")
        sb.append("REPO=<+pipeline.variables.GH_REPO>\n")
        sb.append("REL=<+pipeline.variables.GH_REL_ID>\n")
        sb.append("IDX=<+pipeline.variables.IDX>\n")
        sb.append("TOK='" + tok + "'\n")
        sb.append("up() { curl -sS -f -X POST -H \"Authorization: Bearer \$TOK\" -H \"Content-Type: application/octet-stream\" --data-binary @\"\$1\" \"https://uploads.github.com/repos/\$REPO/releases/\$REL/assets?name=\$2\" >/dev/null; }\n")
        sb.append("L=\"" + ladder + "\"\n")
        sb.append("for Q in $(echo \"\$L\" | tr ',' ' '); do\n")
        sb.append("  ffmpeg -y -ss <+pipeline.variables.START> -t <+pipeline.variables.LEN> -i \"<+pipeline.variables.SRC_URL>\" -an \\\n")
        sb.append("    -vf scale=-2:\$Q -c:v libx264 -preset veryfast -crf 23 -pix_fmt yuv420p \\\n")
        sb.append("    -g 48 -keyint_min 48 -sc_threshold 0 \"out_\$Q.mp4\"\n")
        sb.append("  up \"out_\$Q.mp4\" \"seg-\$Q-\$IDX.mp4\"\n")
        sb.append("done\n")
        sb.append("DUR=$(ffprobe -v error -show_entries format=duration -of csv=p=0 \"<+pipeline.variables.SRC_URL>\" | head -n1 | cut -d. -f1)\n")
        sb.append("echo \"\${DUR:-0}\" > dur.txt\n")
        sb.append("up dur.txt dur.txt\n")
        sb.append("echo ok > \"done-\$IDX.txt\"\n")
        sb.append("up \"done-\$IDX.txt\" \"done-\$IDX.txt\"\n")
        return sb.toString()
    }

    private fun pipelineYaml(c: Ctx, ladder: String): String {
        val cmd = command(ladder).lines().joinToString("\n") { "                      $it" }
        return """
pipeline:
  name: Filmko segment
  identifier: $PIPE_ID
  projectIdentifier: ${c.proj}
  orgIdentifier: ${c.org}
  tags: {}
  variables:
    - name: SRC_URL
      type: String
      value: ""
    - name: START
      type: String
      value: "0"
    - name: LEN
      type: String
      value: "30"
    - name: LADDER
      type: String
      value: "$ladder"
    - name: GH_REPO
      type: String
      value: ""
    - name: GH_REL_ID
      type: String
      value: ""
    - name: IDX
      type: String
      value: "0"
  stages:
    - stage:
        name: seg
        identifier: seg
        type: CI
        spec:
          cloneCodebase: false
          platform:
            os: Linux
            arch: Amd64
          runtime:
            type: Cloud
            spec: {}
          execution:
            steps:
              - step:
                  type: Run
                  name: encode
                  identifier: encode
                  spec:
                    connectorRef: account.harnessImage
                    image: ubuntu:22.04
                    shell: Bash
                    command: |-
$cmd
""".trimIndent()
    }

    /** يعمل خط الأنابيب مرة واحدة لكل توكن (وبيرجّع نص للمستخدم) */
    suspend fun createPipeline(c: Ctx, ladder: String): String {
        val url = "$BASE/pipelines/v2?${q(c)}"
        val r = Http.call("POST", url, hdr(c.token, "application/yaml"), pipelineYaml(c, ladder))
        if (r.code == -1) return "✗ مفيش اتصال بـHarness"
        if (r.code == 401 || r.code == 403) {
            // 401 + INVALID_TOKEN معناها التوكن نفسه باظ (مش خط أنابيب غلط)
            return if (r.body.contains("INVALID_TOKEN", true)) "✗ التوكن باظ، اعمل واحد جديد" else "✗ التوكن مرفوض (${r.code})"
        }
        if (r.code == 404) return "✗ الحساب أو الـorg أو الـproject غلط (404)"
        if (r.code !in 200..299) return "✗ Harness رفض خط الأنابيب (${r.code}): " + r.body.take(120)
        return "✓ خط الأنابيب جاهز"
    }

    /** يشغّل شريحة واحدة ويرجّع رقم التنفيذ */
    suspend fun runSegment(c: Ctx, src: String, start: Long, len: Long, ladder: String, repo: String, relId: String, idx: Int): String {
        val body = JSONObject()
            .put("pipeline", JSONObject().put("identifier", c.pipe.ifBlank { PIPE_ID }))
            .put(
                "variables", org.json.JSONArray()
                    .put(v("SRC_URL", src)).put(v("START", start.toString())).put(v("LEN", len.toString()))
                    .put(v("LADDER", ladder)).put(v("GH_REPO", repo)).put(v("GH_REL_ID", relId)).put(v("IDX", idx.toString()))
            )
        val url = "$BASE/pipeline/execute/${c.pipe.ifBlank { PIPE_ID }}?${q(c)}"
        val r = Http.call("POST", url, hdr(c.token), body.toString())
        if (r.code == -1) return "offline"
        if (r.code !in 200..299) return "err:" + r.body.take(120)
        return try {
            JSONObject(r.body).optJSONObject("data")?.optJSONObject("planExecution")?.optString("uuid").orEmpty()
        } catch (_: Exception) { "" }
    }

    private fun v(name: String, value: String) = JSONObject().put("name", name).put("type", "String").put("value", value)

    class Poll(val status: String, val reason: String) {
        /** قيد الانتظار مش فشل: QueuedGlobalInfraCapacityReached / QueuedLicenseLimitReached
         *  التنفيذ التالت على نفس الحساب بيستنى دوره، وبيتحسب على مساراته الاتنين ومابيتنقلش لغيره. */
        val waiting: Boolean get() = status.startsWith("Queued", true)
        val ok: Boolean get() = status.equals("Success", true)
        val dead: Boolean get() = status.equals("Failed", true)
    }

    /** حالة تنفيذ: QueuedGlobalInfraCapacityReached / Running / Success / Failed + سبب قصير */
    suspend fun poll(c: Ctx, uuid: String): Poll {
        val url = "$BASE/pipelines/execution/v2/$uuid?${q(c)}&renderFullBottomGraph=true"
        val r = Http.call("GET", url, hdr(c.token))
        if (r.code == -1) return Poll("offline", "مفيش اتصال")
        if (r.code !in 200..299) return Poll("error", "رد ${r.code}")
        return try {
            val d = JSONObject(r.body).optJSONObject("data") ?: return Poll("error", "رد غير مفهوم")
            val st = d.optJSONObject("pipelineExecutionSummary")?.optString("status").orEmpty().ifBlank { "Unknown" }
            var why = ""
            if (st.equals("Failed", true)) {
                val nodes = d.optJSONObject("executionGraph")?.optJSONObject("nodeMap")
                if (nodes != null) {
                    val it = nodes.keys()
                    while (it.hasNext()) {
                        val n = nodes.optJSONObject(it.next()) ?: continue
                        val ov = n.optJSONObject("outcomes")?.optJSONObject("output")?.optJSONObject("outputVariables")
                        if (ov != null && ov.length() > 0) { why = ov.toString().take(160); break }
                    }
                }
                if (why.isBlank()) why = "التنفيذ فشل — التفاصيل في سجل الخطوة"
            }
            Poll(st, why)
        } catch (_: Exception) { Poll("error", "رد غير مفهوم") }
    }

    /**
     * سرّ Harness لمكان الرفع: مرة واحدة لكل توكن. المدخلات العادية بتظهر في سجل التنفيذ،
     * فالهيدر بيتحفظ كـSecretText في مدير أسرار الحساب (harnessSecretManager) والخطوة بتقراه بـsecrets.getValue.
     * لو موجود بيتحدّث (PUT) ولو مش موجود بيتعمل (POST).
     */
    suspend fun ensureSecret(c: Ctx, value: String): String {
        val v = value.trim()
        if (v.isBlank()) return "skip"
        val base = "https://app.harness.io/gateway/ng/api/secrets?${q(c)}"
        val body = JSONObject().put(
            "secret", JSONObject()
                .put("type", "SecretText").put("name", SECRET_NAME).put("identifier", SECRET_NAME)
                .put("spec", JSONObject().put("secretManagerIdentifier", "harnessSecretManager")
                    .put("valueType", "Inline").put("value", v))
        ).toString()
        val r = Http.call("POST", base, hdr(c.token), body)
        if (r.code in 200..299) return "✓ السرّ اتعمل"
        if (r.code == 409 || r.body.contains("DUPLICATE", true)) {
            val u = Http.call("PUT", "$base&identifier=$SECRET_NAME", hdr(c.token), body)
            return if (u.code in 200..299) "✓ السرّ اتحدّث" else "✗ تحديث السرّ فشل (${u.code})"
        }
        if (r.code == 401) return "✗ التوكن باظ، اعمل واحد جديد"
        return "✗ سرّ الرفع مش اتعمل (${r.code})"
    }

    /** فحص حقيقي: يعمل خط الأنابيب (أو يتأكد إنه موجود) — نجاحه معناه التوكن والحساب مضبوطين */
    suspend fun verify(token: String, acct: String, org: String, proj: String, ladder: String = "1080,720,480,360,240"): String {
        val t = token.trim()
        if (t.isBlank()) return "✗ حط التوكن الأول"
        if (acct.isBlank()) return "✗ محتاج Account ID (من رابط الحساب في Harness)"
        val c = Ctx(t, acct.trim(), org.trim().ifBlank { "default" }, proj.trim().ifBlank { "default" }, PIPE_ID)
        return createPipeline(c, ladder)
    }
}
