// A Windows logon stays connected while Pairly captures the session's app or desktop.
// No credential storage, drive mapping, clipboard, or public RDP listener.
#include <jni.h>
#include <freerdp/freerdp.h>
#include <freerdp/gdi/gdi.h>
#include <freerdp/settings.h>
#include <winpr/synch.h>
#include <openssl/pem.h>
#include <openssl/crypto.h>

typedef struct {
    rdpContext context;
    unsigned char pin[32];
    BOOL verified;
} PairlyContext;

static int verify(freerdp *rdp, const BYTE *pem, size_t length, const char *host, UINT16 port, DWORD flags)
{
    PairlyContext *session = (PairlyContext *)rdp->context;
    session->verified = FALSE;
    if (!pem || !length || length > INT_MAX || port != 3389 ||
        (flags & (VERIFY_CERT_FLAG_GATEWAY | VERIFY_CERT_FLAG_REDIRECT | VERIFY_CERT_FLAG_HTTP))) return 0;
    BIO *source = BIO_new_mem_buf(pem, (int)length);
    if (!source) return 0;
    X509 *leaf = PEM_read_bio_X509(source, NULL, NULL, NULL);
    BIO_free(source);
    if (!leaf) return 0;
    unsigned char digest[EVP_MAX_MD_SIZE];
    unsigned int size = 0;
    session->verified = X509_digest(leaf, EVP_sha256(), digest, &size) && size == sizeof(session->pin)
        && CRYPTO_memcmp(session->pin, digest, size) == 0
        && X509_cmp_current_time(X509_get0_notBefore(leaf)) < 0
        && X509_cmp_current_time(X509_get0_notAfter(leaf)) > 0;
    X509_free(leaf);
    return session->verified ? 2 : 0;
}

static BOOL connected(freerdp *rdp)
{
    if (!((PairlyContext *)rdp->context)->verified) return FALSE;
    return gdi_init(rdp, PIXEL_FORMAT_XRGB32);
}

static BOOL set_text(JNIEnv *env, rdpSettings *s, FreeRDP_Settings_Keys_String key, jbyteArray value)
{
    if (!value) return FALSE;
    jsize n = (*env)->GetArrayLength(env, value);
    if (n > 4096) return FALSE;
    char text[4097] = {0};
    (*env)->GetByteArrayRegion(env, value, 0, n, (jbyte *)text);
    BOOL result = !(*env)->ExceptionCheck(env) && !memchr(text, 0, n)
        && freerdp_settings_set_string(s, key, text);
    OPENSSL_cleanse(text, sizeof(text));
    if (key == FreeRDP_Password) (*env)->SetByteArrayRegion(env, value, 0, n, (jbyte *)text);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_dev_pairly_android_continuity_remote_WindowsSession_connect(
    JNIEnv *env, jobject self, jbyteArray host, jbyteArray user, jbyteArray domain,
    jbyteArray password, jbyteArray pin)
{
    if (!pin || (*env)->GetArrayLength(env, pin) != 32) return JNI_FALSE;
    jclass cls = (*env)->GetObjectClass(env, self);
    jmethodID alive = (*env)->GetMethodID(env, cls, "keepSession", "(Z)Z");
    if (!alive) return JNI_FALSE;
    freerdp *rdp = freerdp_new();
    if (!rdp) return JNI_FALSE;
    BOOL ok = FALSE;
    rdp->ContextSize = sizeof(PairlyContext);
    rdp->VerifyX509Certificate = verify;
    rdp->PostConnect = connected;
    if (!freerdp_context_new(rdp)) goto end;
    PairlyContext *session = (PairlyContext *)rdp->context;
    (*env)->GetByteArrayRegion(env, pin, 0, 32, (jbyte *)session->pin);
    rdpSettings *s = rdp->context->settings;
    if (!set_text(env, s, FreeRDP_ServerHostname, host) ||
        !set_text(env, s, FreeRDP_Username, user) ||
        !set_text(env, s, FreeRDP_Domain, domain) ||
        !set_text(env, s, FreeRDP_Password, password) ||
        !freerdp_settings_set_bool(s, FreeRDP_ExternalCertificateManagement, TRUE) ||
        !freerdp_settings_set_bool(s, FreeRDP_NlaSecurity, TRUE) ||
        !freerdp_settings_set_bool(s, FreeRDP_RdpSecurity, FALSE) ||
        !freerdp_settings_set_bool(s, FreeRDP_TlsSecurity, FALSE) ||
        !freerdp_settings_set_bool(s, FreeRDP_ExtSecurity, FALSE) ||
        !freerdp_settings_set_bool(s, FreeRDP_AadSecurity, FALSE) ||
        !freerdp_settings_set_bool(s, FreeRDP_RdstlsSecurity, FALSE) ||
        !freerdp_settings_set_bool(s, FreeRDP_AutoReconnectionEnabled, FALSE) ||
        !freerdp_settings_set_uint32(s, FreeRDP_TcpConnectTimeout, 8000) ||
        !freerdp_settings_set_uint32(s, FreeRDP_DesktopWidth, 1920) ||
        !freerdp_settings_set_uint32(s, FreeRDP_DesktopHeight, 1080)) goto cleanup;
    if (!(*env)->CallBooleanMethod(env, self, alive, JNI_FALSE)) goto cleanup;
    ok = freerdp_connect(rdp);
    if (ok && session->verified) {
        if (!freerdp_settings_set_string(s, FreeRDP_Password, NULL)) goto disconnect;
        rdpContext *ctx = rdp->context;
        // The authorized Pairly stream carries the picture and sound.
        if (ctx->update->SuppressOutput) ctx->update->SuppressOutput(ctx, 0, NULL);
        while (!freerdp_shall_disconnect_context(ctx) &&
               (*env)->CallBooleanMethod(env, self, alive, JNI_TRUE)) {
            HANDLE events[64];
            DWORD count = freerdp_get_event_handles(ctx, events, ARRAYSIZE(events));
            if (!count || WaitForMultipleObjects(count, events, FALSE, 150) == WAIT_FAILED ||
                !freerdp_check_event_handles(ctx)) break;
        }
    }
disconnect:
    freerdp_disconnect(rdp);
    if (rdp->context->gdi) gdi_free(rdp);
cleanup:
    freerdp_context_free(rdp);
end:
    freerdp_free(rdp);
    return ok ? JNI_TRUE : JNI_FALSE;
}
