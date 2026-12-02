package com.filmko.app

import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class SealTest {
    private val pipelineBlob =
        "1.1.gUpxzkvCd_ps71UgB2L4JesHP1k9KzPRap4DrFidSyvcrbrKTtJsqv_bOYAPIA4JpSpL9BEOjMblDFaO8A"

    @Test fun bakedKeyIsPresent() {
        assertTrue("SEAL_KEY is empty in this build", BuildConfig.SEAL_KEY.isNotBlank())
        assertEquals(32, Base64.decode(BuildConfig.SEAL_KEY, Base64.DEFAULT).size)
    }

    @Test fun bakedKeyUnsealsThePipelineCheckBlob() {
        val raw = Base64.decode(pipelineBlob.substring(4), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val key = Base64.decode(BuildConfig.SEAL_KEY, Base64.DEFAULT)
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw, 0, 12))
        ci.updateAAD("sealcheck".toByteArray())
        val pt = String(ci.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        assertEquals("filmko seal check 2026-12-02 kid1", pt)
    }

    @Test fun sealAndOpenRoundTripUnderTheBakedKey() {
        val sealed = Seal.seal("support", mapOf("enabled" to true, "gapMin" to 30))
        assertTrue("Seal.seal returned null - no key in this build", sealed != null)
        val back = Seal.open("support", mapOf("_c" to sealed))
        assertEquals(true, back["enabled"])
        assertEquals(30, back["gapMin"])
    }
}
